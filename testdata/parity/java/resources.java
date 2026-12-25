package com.example.io;

public final class ReportStore {

    private static ReportStore instance;
    private final Object lock = new Object();

    public static synchronized ReportStore get() {
        if (instance == null) instance = new ReportStore();
        return instance;
    }

    public synchronized void touch() {
        version++;
    }

    public void export(Path target) throws IOException {
        // Stream all rows into the target file
        try (Connection conn = pool.open();
             var stmt = conn.prepareStatement("SELECT * FROM reports"); // closed in reverse order
             this.audit) {
            write(stmt, target);
        } catch (SQLException | TimeoutException e) {
            // Database problems surface as I/O problems
            // to keep the signature small
            throw new IOException("Export failed", e);
        } catch (final RuntimeException e) {
            throw e;
        } finally {
            metrics.count("export");
        }

        try {
            Files.delete(target);
        }
        // A missing file is fine
        catch (NoSuchFileException ignored) {
        }

        try {
            upload(target);
        } finally {
            /* always */ cleanUp();
            notifyAll();
        }

        synchronized (lock) {
            version = 0;
        }
    }
}
