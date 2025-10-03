import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Single-file demonstration of a simple in-memory Digital Wallet System.
 * Features:
 *  - Create wallet accounts with initial balance
 *  - Transfer money between wallets (PIN-protected)
 *  - Show transaction history per wallet
 *
 * Notes:
 *  - This is a demo; for production you should use persistent storage (DB),
 *    secure PIN handling (salted hash), proper authentication, and audit logs.
 */
public class DigitalWalletSystem {

    /* ---------- Models ---------- */
    static class Transaction {
        enum Type { CREDIT, DEBIT }

        final UUID id = UUID.randomUUID();
        final Instant timestamp = Instant.now();
        final Type type;
        final long counterpartyWalletId; // other side of transaction
        final BigDecimal amount;
        final String note;

        Transaction(Type type, long counterpartyWalletId, BigDecimal amount, String note) {
            this.type = type;
            this.counterpartyWalletId = counterpartyWalletId;
            this.amount = amount;
            this.note = note;
        }

        @Override
        public String toString() {
            var fmt = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
                    .withZone(ZoneId.systemDefault());
            return String.format("[%s] %s %s with wallet %d — %s (id=%s)",
                    fmt.format(timestamp), type, amount, counterpartyWalletId, note, id);
        }
    }

    static class Wallet {
        final long id;
        final String ownerName;
        private BigDecimal balance;
        private final String pinHash; // hashed PIN
        private final List<Transaction> transactions = new ArrayList<>();

        Wallet(long id, String ownerName, BigDecimal initialBalance, String pinHash) {
            this.id = id;
            this.ownerName = ownerName;
            this.balance = initialBalance;
            this.pinHash = pinHash;
        }

        BigDecimal getBalance() {
            return balance;
        }

        void credit(BigDecimal amount) {
            balance = balance.add(amount);
        }

        void debit(BigDecimal amount) {
            balance = balance.subtract(amount);
        }

        void addTransaction(Transaction tx) {
            transactions.add(tx);
        }

        List<Transaction> getTransactions() {
            return Collections.unmodifiableList(transactions);
        }

        boolean verifyPin(String pin) {
            return WalletUtils.hashPin(pin).equals(pinHash);
        }

        @Override
        public String toString() {
            return String.format("Wallet{id=%d, owner='%s', balance=%s}", id, ownerName, balance);
        }
    }

    /* ---------- Utilities ---------- */
    static class WalletUtils {
        static String hashPin(String pin) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] digest = md.digest(pin.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                for (byte b : digest) sb.append(String.format("%02x", b));
                return sb.toString();
            } catch (NoSuchAlgorithmException e) {
                throw new RuntimeException(e);
            }
        }
    }

    /* ---------- Service (thread-safe) ---------- */
    static class WalletService {
        private final Map<Long, Wallet> wallets = new ConcurrentHashMap<>();
        private final Map<Long, Lock> locks = new ConcurrentHashMap<>();
        private long nextId = 1L;

        public synchronized Wallet createWallet(String ownerName, BigDecimal initialBalance, String pin) {
            long id = nextId++;
            String pinHash = WalletUtils.hashPin(pin);
            Wallet w = new Wallet(id, ownerName, initialBalance, pinHash);
            wallets.put(id, w);
            locks.put(id, new ReentrantLock());
            return w;
        }

        public Optional<Wallet> getWallet(long id) {
            return Optional.ofNullable(wallets.get(id));
        }

        public List<Transaction> getTransactionHistory(long walletId) {
            Wallet w = wallets.get(walletId);
            if (w == null) return Collections.emptyList();
            return w.getTransactions();
        }

        /**
         * Transfer amount from one wallet to another. Requires sender PIN.
         * Thread-safe and avoids deadlock by ordering locks on wallet id.
         */
        public void transfer(long fromId, long toId, BigDecimal amount, String pin, String note) {
            if (fromId == toId) throw new IllegalArgumentException("Cannot transfer to the same wallet");
            if (amount.compareTo(BigDecimal.ZERO) <= 0) throw new IllegalArgumentException("Amount must be positive");

            Wallet from = wallets.get(fromId);
            Wallet to = wallets.get(toId);
            if (from == null || to == null) throw new NoSuchElementException("Wallet not found");

            // Verify PIN
            if (!from.verifyPin(pin)) throw new SecurityException("Invalid PIN");

            // Acquire locks in consistent order (lower id first)
            long low = Math.min(fromId, toId);
            long high = Math.max(fromId, toId);
            Lock lockLow = locks.get(low);
            Lock lockHigh = locks.get(high);

            lockLow.lock();
            lockHigh.lock();
            try {
                if (from.getBalance().compareTo(amount) < 0) throw new IllegalStateException("Insufficient funds");

                from.debit(amount);
                to.credit(amount);

                Transaction debitTx = new Transaction(Transaction.Type.DEBIT, toId, amount, note);
                Transaction creditTx = new Transaction(Transaction.Type.CREDIT, fromId, amount, note);

                from.addTransaction(debitTx);
                to.addTransaction(creditTx);
            } finally {
                lockHigh.unlock();
                lockLow.unlock();
            }
        }

        public Collection<Wallet> listWallets() {
            return wallets.values();
        }
    }

    /* ---------- Simple CLI demo ---------- */
    public static void main(String[] args) {
        WalletService svc = new WalletService();
        Scanner sc = new Scanner(System.in);

        System.out.println("=== Simple Digital Wallet System (demo) ===");

        // Seed: create two wallets
        Wallet w1 = svc.createWallet("Alice", new BigDecimal("1000.00"), "1234");
        Wallet w2 = svc.createWallet("Bob", new BigDecimal("250.00"), "2222");
        System.out.println("Created demo wallets:");
        System.out.println(w1);
        System.out.println(w2);
        System.out.println();

        while (true) {
            System.out.println("\nCommands: list | create | balance <id> | send <fromId> <toId> <amount> | history <id> | exit");
            System.out.print("> ");
            String line = sc.nextLine().trim();
            if (line.isEmpty()) continue;
            String[] parts = line.split("\\s+");
            try {
                switch (parts[0].toLowerCase(Locale.ROOT)) {
                    case "list":
                        for (Wallet w : svc.listWallets()) System.out.println(w);
                        break;
                    case "create":
                        System.out.print("Owner name: ");
                        String owner = sc.nextLine().trim();
                        System.out.print("Initial balance: ");
                        BigDecimal init = new BigDecimal(sc.nextLine().trim());
                        System.out.print("Choose 4-digit PIN: ");
                        String pin = sc.nextLine().trim();
                        Wallet nw = svc.createWallet(owner, init, pin);
                        System.out.println("Created: " + nw);
                        break;
                    case "balance":
                        if (parts.length < 2) { System.out.println("Usage: balance <id>"); break; }
                        long id = Long.parseLong(parts[1]);
                        svc.getWallet(id).ifPresentOrElse(
                                w -> System.out.println(w.ownerName + " balance = " + w.getBalance()),
                                () -> System.out.println("Wallet not found")
                        );
                        break;
                    case "send":
                        if (parts.length < 4) { System.out.println("Usage: send <fromId> <toId> <amount>"); break; }
                        long fromId = Long.parseLong(parts[1]);
                        long toId = Long.parseLong(parts[2]);
                        BigDecimal amt = new BigDecimal(parts[3]);
                        System.out.print("Enter PIN for wallet " + fromId + ": ");
                        String pinInput = sc.nextLine().trim();
                        System.out.print("Note (optional): ");
                        String note = sc.nextLine().trim();
                        svc.transfer(fromId, toId, amt, pinInput, note);
                        System.out.println("Transfer OK");
                        break;
                    case "history":
                        if (parts.length < 2) { System.out.println("Usage: history <id>"); break; }
                        long hid = Long.parseLong(parts[1]);
                        List<Transaction> hist = svc.getTransactionHistory(hid);
                        if (hist.isEmpty()) System.out.println("No transactions or wallet not found");
                        else hist.forEach(t -> System.out.println(t));
                        break;
                    case "exit":
                        System.out.println("Goodbye");
                        return;
                    default:
                        System.out.println("Unknown command: " + parts[0]);
                }
            } catch (Exception ex) {
                System.out.println("Error: " + ex.getMessage());
            }
        }
    }
}
