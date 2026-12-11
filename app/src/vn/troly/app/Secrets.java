package vn.troly.app;

/** Giá trị được điền lúc build từ GitHub Secrets, không lưu trong mã nguồn công khai. */
final class Secrets {
    private Secrets() {}
    private static final String NTFY = "__NTFY_TOPIC__";

    static String ntfy() { return NTFY.startsWith("__") ? "" : NTFY; }
}
