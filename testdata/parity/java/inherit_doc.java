/** Runs jobs. Methods that only inherit their documentation have no description of their own. */
class JobRunner extends Runner {

    /** {@inheritDoc} */
    @Override
    public void run() {
        super.run();
    }

    /**
     * {@inheritDoc}
     *
     * @param job the job to stop
     */
    @Override
    public void stop(Job job) {
        super.stop(job);
    }

    /** {@inheritDoc} */
    public void pause() {
        super.pause();
    }

    /// {@inheritDoc}
    public void resume() {
        super.resume();
    }

    /**
     * {@inheritDoc}
     *
     * Retries failed jobs once.
     */
    @Override
    public void retry(Job job) {
        super.retry(job);
        super.retry(job);
    }

    // Closes the queue as well
    @Override
    public void close() {
        try {
            super.close();
        } catch (IOException e) {
            // -----------------
            // Reports the error
            // NOPMD
            // but goes on
            // -----------------
            report(e);
        }
    }
}
