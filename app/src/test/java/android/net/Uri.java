package android.net;

public abstract class Uri {
    private final String uriString;

    protected Uri(String uriString) {
        this.uriString = uriString;
    }

    public static Uri parse(String uriString) {
        return new StringUri(uriString);
    }

    public static Uri fromFile(java.io.File file) {
        return new StringUri("file://" + file.getAbsolutePath());
    }

    public String getScheme() {
        if (uriString == null) return null;
        int idx = uriString.indexOf(":");
        return idx >= 0 ? uriString.substring(0, idx) : null;
    }

    public String getAuthority() {
        if (uriString == null) return null;
        int schemeIdx = uriString.indexOf("://");
        if (schemeIdx < 0) return null;
        String afterScheme = uriString.substring(schemeIdx + 3);
        int end = -1;
        for (int i = 0; i < afterScheme.length(); i++) {
            char c = afterScheme.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        return end >= 0 ? afterScheme.substring(0, end) : afterScheme;
    }

    public String getPath() {
        if (uriString == null) return null;
        int schemeIdx = uriString.indexOf("://");
        if (schemeIdx >= 0) {
            String afterScheme = uriString.substring(schemeIdx + 3);
            int start = afterScheme.indexOf('/');
            if (start < 0) return null;
            int end = afterScheme.indexOf('?');
            if (end < 0) end = afterScheme.indexOf('#');
            if (end >= 0 && end > start) {
                return afterScheme.substring(start, end);
            }
            return afterScheme.substring(start);
        }
        int colonIdx = uriString.indexOf(':');
        if (colonIdx >= 0) {
            String afterScheme = uriString.substring(colonIdx + 1);
            int end = afterScheme.indexOf('?');
            if (end < 0) end = afterScheme.indexOf('#');
            if (end >= 0) return afterScheme.substring(0, end);
            return afterScheme;
        }
        return null;
    }

    public static String encode(String s) {
        if (s == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ||
                c == '_' || c == '-' || c == '.' || c == '~') {
                sb.append(c);
            } else {
                sb.append(String.format("%%%02X", (int) c));
            }
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return uriString;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Uri uri = (Uri) o;
        return uriString != null ? uriString.equals(uri.uriString) : uri.uriString == null;
    }

    @Override
    public int hashCode() {
        return uriString != null ? uriString.hashCode() : 0;
    }

    private static class StringUri extends Uri {
        StringUri(String uriString) {
            super(uriString);
        }
    }
}
