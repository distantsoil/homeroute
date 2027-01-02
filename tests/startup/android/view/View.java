// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.view;
import android.content.Context;
/** Host ownership/visibility boundary double, not Android traversal. */
public class View {
    public static final int IMPORTANT_FOR_ACCESSIBILITY_NO=2;
    public interface OnAttachStateChangeListener {
        void onViewAttachedToWindow(View view);
        void onViewDetachedFromWindow(View view);
    }
    public OnAttachStateChangeListener attachment;
    ViewParent parent;
    private Object tag;
    private float alpha=1;
    private ViewGroup.LayoutParams params=new ViewGroup.LayoutParams();
    public void addOnAttachStateChangeListener(OnAttachStateChangeListener listener) { attachment=listener; }
    public Context getContext() { return null; }
    public Object getTag() { return tag; }
    public void setTag(Object value) { tag=value; }
    public ViewParent getParent() { return parent; }
    public boolean isShown() { return parent != null; }
    public boolean windowFocused=true;
    public boolean hasWindowFocus() { return windowFocused; }
    public ViewGroup.LayoutParams getLayoutParams() { return params; }
    public void setLayoutParams(ViewGroup.LayoutParams value) { params=value; }
    public void setAlpha(float value) { alpha=value; }
    public float getAlpha() { return alpha; }
    public void setClickable(boolean value) {}
    public void setFocusable(boolean value) {}
    public void setImportantForAccessibility(int value) {}
    public int getWidth() { return 800; }
    public int getHeight() { return 480; }
}
