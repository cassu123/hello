package android.content;

import java.util.Objects;

public class ComponentName {
    private final String mPackage;
    private final String mClass;

    public ComponentName(String pkg, String cls) {
        this.mPackage = pkg;
        this.mClass = cls;
    }

    public String getPackageName() {
        return mPackage;
    }

    public String getClassName() {
        return mClass;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        ComponentName that = (ComponentName) o;
        return Objects.equals(mPackage, that.mPackage) && Objects.equals(mClass, that.mClass);
    }

    @Override
    public int hashCode() {
        return Objects.hash(mPackage, mClass);
    }
}
