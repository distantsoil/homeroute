// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.view;
import java.util.ArrayList;
import java.util.List;
/** Host sibling identity/order only. */
public class ViewGroup extends View implements ViewParent {
    public static class LayoutParams {}
    public static class MarginLayoutParams extends LayoutParams {
        public int leftMargin;
        public MarginLayoutParams() {}
        public MarginLayoutParams(MarginLayoutParams source) { leftMargin=source.leftMargin; }
    }
    public final List<View> children=new ArrayList<View>();
    public int indexOfChild(View child) { return children.indexOf(child); }
    public View getChildAt(int index) { return index >= 0 && index < children.size() ? children.get(index) : null; }
    public void addView(View child, int index, LayoutParams params) {
        children.add(index,child); child.parent=this; child.setLayoutParams(params);
    }
    public void removeView(View child) { children.remove(child); child.parent=null; }
}
