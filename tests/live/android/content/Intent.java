package android.content;
public class Intent {
    private final String action;
    private String name;
    public Intent(String action) { this.action = action; }
    public String getAction() { return action; }
    public Intent setPackage(String value) { name = value; return this; }
    public String getPackage() { return name; }
    public Intent addCategory(String value) { return this; }
    public Intent addFlags(int value) { return this; }
}
