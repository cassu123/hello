package android.content;

import android.net.Uri;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class Intent {
    public static final int FLAG_ACTIVITY_NEW_TASK = 0x10000000;
    public static final int FLAG_ACTIVITY_CLEAR_TOP = 0x04000000;
    public static final String ACTION_VIEW = "android.intent.action.VIEW";

    private String mAction;
    private Uri mData;
    private String mType;
    private String mPackage;
    private ComponentName mComponent;
    private Set<String> mCategories;
    private int mFlags;
    private final Map<String, Object> mExtras = new HashMap<>();

    public Intent() {}

    public Intent(String action) {
        this.mAction = action;
    }

    public Intent(Context context, Class<?> cls) {
        if (context != null && cls != null) {
            this.mComponent = new ComponentName(context.getPackageName(), cls.getName());
        }
    }

    public Intent setAction(String action) {
        this.mAction = action;
        return this;
    }

    public String getAction() {
        return mAction;
    }

    public Intent setData(Uri data) {
        this.mData = data;
        return this;
    }

    public Uri getData() {
        return mData;
    }

    public Intent setType(String type) {
        this.mType = type;
        return this;
    }

    public String getType() {
        return mType;
    }

    public Intent setPackage(String packageName) {
        this.mPackage = packageName;
        return this;
    }

    public String getPackage() {
        return mPackage;
    }

    public Intent setComponent(ComponentName component) {
        this.mComponent = component;
        return this;
    }

    public ComponentName getComponent() {
        return mComponent;
    }

    public Intent setFlags(int flags) {
        this.mFlags = flags;
        return this;
    }

    public Intent addFlags(int flags) {
        this.mFlags |= flags;
        return this;
    }

    public int getFlags() {
        return mFlags;
    }

    public Intent putExtra(String name, String value) {
        mExtras.put(name, value);
        return this;
    }

    public Intent putExtra(String name, int value) {
        mExtras.put(name, value);
        return this;
    }

    public Intent putExtra(String name, boolean value) {
        mExtras.put(name, value);
        return this;
    }

    public String getStringExtra(String name) {
        Object val = mExtras.get(name);
        return val instanceof String ? (String) val : null;
    }

    public boolean filterEquals(Intent other) {
        if (other == null) return false;
        if (!Objects.equals(this.mAction, other.mAction)) return false;
        if (!Objects.equals(this.mData, other.mData)) return false;
        if (!Objects.equals(this.mType, other.mType)) return false;
        if (!Objects.equals(this.mPackage, other.mPackage)) return false;
        if (!Objects.equals(this.mComponent, other.mComponent)) return false;
        return Objects.equals(this.mCategories, other.mCategories);
    }
}
