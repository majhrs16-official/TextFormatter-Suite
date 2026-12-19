package me.majhrs16.suite.manager.spi;

/** Result of a repository-backed package removal. */
public final class RemoveResult {
    private final boolean success;
    private final String packageName;
    private final String error;

    public RemoveResult(boolean success, String packageName, String error) {
        this.success = success;
        this.packageName = packageName;
        this.error = error;
    }

    public boolean success() { return success; }
    public String packageName() { return packageName; }
    public String error() { return error; }
}
