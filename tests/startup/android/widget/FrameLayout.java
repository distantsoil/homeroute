// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package android.widget;
import android.view.ViewGroup;
/** Layout-parameter ownership only; no Android measurement or drawing. */
public class FrameLayout extends ViewGroup {
    public static class LayoutParams extends ViewGroup.MarginLayoutParams {
        public int gravity;
        public LayoutParams(ViewGroup.MarginLayoutParams source) { super(source); }
    }
}
