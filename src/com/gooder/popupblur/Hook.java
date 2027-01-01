package com.gooder.popupblur;

import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class Hook implements IXposedHookLoadPackage {
    private static final String PKG_LAUNCHER = "com.android.launcher3";
    private static final String PKG_SYSTEMUI = "com.android.systemui";
    private static final String LAUNCHER_POPUP_CLASS = "com.android.launcher3.popup.PopupContainer";

    private static final int BLUR_RADIUS = 80;
    private static final float DEFAULT_CORNER_DP = 28f;
    private static final int TINT_DARK = 0x66202020;
    private static final int TINT_LIGHT = 0x66F0F0F0;

    private static final Map<View, VolumeWatcher> sWatchers = new WeakHashMap<>();
    private static final Map<View, BlurState> sBlurStates = new WeakHashMap<>();
    private static final Set<String> sLoggedSignatures = Collections.synchronizedSet(new HashSet<>());
    private static boolean sCrossBlurLogged = false;

    private static final Set<String> KNOWN_CARD_IDS = new HashSet<>();
    private static final String[] VOLUME_MARKER_IDS = {
        "volume_dialog",
        "volume_dialog_container",
        "volume_dialog_rows",
        "volume_drawer_container",
        "volume_panel",
        "volume_panel_dialog",
        "volume_panel_root",
        "volume_ringer",
        "volume_row",
        "odi_captions"
    };

    private static final String[] SKIP_ID_SUBSTRINGS = {
        "slider",
        "track",
        "progress",
        "thumb",
        "seekbar",
        "inactive",
        "active",
        "divider",
        "handle",
        "label",
        "percent",
        "value",
        "text"
    };

    static {
        KNOWN_CARD_IDS.add("volume_dialog_container");
        KNOWN_CARD_IDS.add("volume_dialog_background");
        KNOWN_CARD_IDS.add("volume_drawer_container");
        KNOWN_CARD_IDS.add("volume_panel_container");
        KNOWN_CARD_IDS.add("volume_panel_background");
        KNOWN_CARD_IDS.add("volume_panel_card");
        KNOWN_CARD_IDS.add("volume_dialog_rows");
        KNOWN_CARD_IDS.add("volume_dialog_main");
        KNOWN_CARD_IDS.add("volume_ringer_and_drawer_container");
        KNOWN_CARD_IDS.add("volume_dialog_top");
        KNOWN_CARD_IDS.add("volume_dialog_bottom");
        KNOWN_CARD_IDS.add("volume_settings_button_container");
        KNOWN_CARD_IDS.add("settings_container");
        KNOWN_CARD_IDS.add("volume_expand_button_container");
        KNOWN_CARD_IDS.add("odi_captions_tooltip_view");
    }

    private static final class BlurState {
        Drawable blurDrawable;
        boolean autoPillRadius;
        int lastW;
        int lastH;
        int tint;
        float tl, tr, bl, br;
    }

    private static final class BgInfo {
        boolean isAlreadyBlur;
        boolean hasSolidColor;
        int color;
        boolean isOval;
        boolean hasUniformRadius;
        float uniformRadius;
        float[] radii; // [TL, TR, BL, BR]
        String drawableName = "-";
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (PKG_SYSTEMUI.equals(lpparam.packageName)) {
            hookSystemUi();
            return;
        }
        if (PKG_LAUNCHER.equals(lpparam.packageName)) {
            XposedBridge.log("PopupBlur: loaded in " + lpparam.packageName);
            hookLauncher();
        }
    }

    private void hookLauncher() {
        XposedHelpers.findAndHookMethod(
            View.class,
            "onAttachedToWindow",
            new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    final View v = (View) param.thisObject;
                    if (!LAUNCHER_POPUP_CLASS.equals(v.getClass().getName())) {
                        return;
                    }
                    v.post(new Runnable() {
                        @Override
                        public void run() {
                            applyLauncherPopup(v);
                        }
                    });
                }
            }
        );
    }

    private static void applyLauncherPopup(View v) {
        try {
            Object vri = XposedHelpers.callMethod(v, "getViewRootImpl");
            if (vri == null) return;
            Drawable blur = (Drawable) XposedHelpers.callMethod(vri, "createBackgroundBlurDrawable");
            float radius = dp(v, DEFAULT_CORNER_DP);
            XposedHelpers.callMethod(blur, "setBlurRadius", BLUR_RADIUS);
            XposedHelpers.callMethod(blur, "setCornerRadius", radius);
            XposedHelpers.callMethod(blur, "setColor", TINT_DARK);
            clearBackgrounds(v);
            v.setBackground(blur);
            XposedBridge.log("PopupBlur: applied launcher " + v.getWidth() + "x" + v.getHeight());
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void clearBackgrounds(View v) {
        if (!(v instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) v;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ViewGroup) {
                c.setBackground(null);
            }
            clearBackgrounds(c);
        }
    }

    private void hookSystemUi() {
        XposedBridge.log("PopupBlur: loaded in systemui");
        XposedHelpers.findAndHookMethod(
            View.class,
            "onAttachedToWindow",
            new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    final View v = (View) param.thisObject;
                    if (v.getParent() instanceof View) {
                        return;
                    }
                    onSystemUiRootAttached(v);
                }
            }
        );
    }

    private static void onSystemUiRootAttached(final View root) {
        if (sWatchers.containsKey(root)) {
            return;
        }
        String title = getWindowTitle(root);
        String cls = root.getClass().getName();
        boolean obviousVolume = isVolumeTitleOrClass(title, cls);
        if (obviousVolume) {
            attachVolumeWatcher(root, true);
        } else if (cls.endsWith("DecorView")) {
            // Defer lightweight inspection in case title is set late or differs on custom ROMs.
            final int[] attempts = new int[]{0};
            final Runnable probe = new Runnable() {
                @Override
                public void run() {
                    if (!root.isAttachedToWindow() || sWatchers.containsKey(root)) {
                        return;
                    }
                    String t = getWindowTitle(root);
                    String c = root.getClass().getName();
                    if (isVolumeTitleOrClass(t, c) || containsVolumeMarker(root, 0)) {
                        attachVolumeWatcher(root, true);
                        return;
                    }
                    attempts[0]++;
                    if (attempts[0] == 1) {
                        root.postDelayed(this, 300L);
                    } else if (attempts[0] == 2) {
                        root.postDelayed(this, 600L);
                    }
                }
            };
            root.postDelayed(probe, 100L);
        }
    }

    private static boolean isVolumeTitleOrClass(String title, String className) {
        if (title != null) {
            String t = title.toLowerCase(Locale.ROOT);
            if (t.contains("volume")) return true;
        }
        if (className != null) {
            String c = className.toLowerCase(Locale.ROOT);
            if (c.contains("volume")) return true;
        }
        return false;
    }

    private static boolean containsVolumeMarker(View v, int depth) {
        if (depth > 8 || v == null) return false;
        String id = getEntryName(v);
        if (!"-".equals(id)) {
            String low = id.toLowerCase(Locale.ROOT);
            for (int i = 0; i < VOLUME_MARKER_IDS.length; i++) {
                if (low.contains(VOLUME_MARKER_IDS[i])) {
                    return true;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int n = Math.min(vg.getChildCount(), 24);
            for (int i = 0; i < n; i++) {
                if (containsVolumeMarker(vg.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void attachVolumeWatcher(final View root, boolean scanNow) {
        if (sWatchers.containsKey(root)) return;
        final VolumeWatcher watcher = new VolumeWatcher(root);
        sWatchers.put(root, watcher);
        root.addOnAttachStateChangeListener(watcher);
        ViewTreeObserver vto = root.getViewTreeObserver();
        if (vto != null && vto.isAlive()) {
            vto.addOnGlobalLayoutListener(watcher);
        }
        if (scanNow) {
            watcher.scheduleScan(0L);
            root.postDelayed(watcher.scanTask, 150L);
            root.postDelayed(watcher.scanTask, 450L);
        }
    }

    private static final class VolumeWatcher
            implements ViewTreeObserver.OnGlobalLayoutListener, View.OnAttachStateChangeListener {
        private final View root;
        private boolean pending;
        final Runnable scanTask = new Runnable() {
            @Override
            public void run() {
                pending = false;
                if (!root.isAttachedToWindow()) return;
                scanAndBlurVolume(root);
            }
        };

        VolumeWatcher(View root) {
            this.root = root;
        }

        void scheduleScan(long delayMs) {
            if (pending) return;
            pending = true;
            if (delayMs <= 0L) {
                root.post(scanTask);
            } else {
                root.postDelayed(scanTask, delayMs);
            }
        }

        @Override
        public void onGlobalLayout() {
            scheduleScan(60L);
        }

        @Override
        public void onViewAttachedToWindow(View v) {}

        @Override
        public void onViewDetachedFromWindow(View v) {
            root.removeCallbacks(scanTask);
            root.removeOnAttachStateChangeListener(this);
            ViewTreeObserver vto = root.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.removeOnGlobalLayoutListener(this);
            }
            sWatchers.remove(root);
        }
    }

    private static void logCrossBlurSupport(View v) {
        if (sCrossBlurLogged) return;
        sCrossBlurLogged = true;
        try {
            Object wm = v.getContext().getSystemService(WindowManager.class);
            if (wm != null) {
                Method m = wm.getClass().getMethod("isCrossWindowBlurEnabled");
                Object enabled = m.invoke(wm);
                XposedBridge.log("PopupBlur: isCrossWindowBlurEnabled=" + enabled);
            }
        } catch (Throwable t) {
            XposedBridge.log("PopupBlur: crossWindowBlur check failed: " + t.getMessage());
        }
    }

    private static void scanAndBlurVolume(View root) {
        try {
            if (root.getVisibility() != View.VISIBLE) return;
            logCrossBlurSupport(root);

            DisplayMetrics dm = root.getResources().getDisplayMetrics();
            int screenW = dm.widthPixels;
            int screenH = dm.heightPixels;
            String title = getWindowTitle(root);

            Set<View> protectedParents = new HashSet<>();
            StringBuilder logBuf = new StringBuilder();
            int[] matchedCount = new int[]{0};
            boolean[] sawCompose = new boolean[]{false};

            traverseAndApply(root, 0, screenW, screenH, protectedParents, logBuf, matchedCount, sawCompose);

            // Log each distinct window layout signature once to keep LSPosed logs clean & useful.
            String sig = title + "|" + root.getWidth() + "x" + root.getHeight()
                + "|c=" + matchedCount[0] + "|cmp=" + sawCompose[0] + "|len=" + logBuf.length();
            if (sLoggedSignatures.add(sig)) {
                XposedBridge.log("PopupBlur: sysui window title=" + title
                    + " cls=" + root.getClass().getName()
                    + " size=" + root.getWidth() + "x" + root.getHeight()
                    + " blurred=" + matchedCount[0]
                    + " compose=" + sawCompose[0]);
                if (logBuf.length() > 0) {
                    XposedBridge.log(logBuf.toString());
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void traverseAndApply(
            View v,
            int depth,
            int screenW,
            int screenH,
            Set<View> protectedParents,
            StringBuilder logBuf,
            int[] matchedCount,
            boolean[] sawCompose) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getAlpha() <= 0.01f) {
            return;
        }
        if (protectedParents.contains(v)) {
            return;
        }
        int w = v.getWidth();
        int h = v.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        String cls = v.getClass().getName();
        String id = getEntryName(v);
        String idLow = id.toLowerCase(Locale.ROOT);

        if (cls.contains("AndroidComposeView") || cls.contains("ComposeView")) {
            sawCompose[0] = true;
            appendLine(logBuf, depth, cls, id, v, "COMPOSE", null, 0);
            return;
        }

        // If we already applied blur to this view, refresh corners/size if needed and skip children.
        Drawable currentBg = v.getBackground();
        if (isBlurDrawable(currentBg)) {
            BlurState state = sBlurStates.get(v);
            if (state != null && (state.lastW != w || state.lastH != h)) {
                updateBlurCorners(v, state, w, h);
            }
            if (!(v instanceof ViewGroup) && (pxToDp(v, w) >= 180f || pxToDp(v, h) >= 120f)) {
                protectSiblings(v, protectedParents);
            }
            matchedCount[0]++;
            appendLine(logBuf, depth, cls, id, v, "BLUR-OK", null, 0);
            return;
        }

        BgInfo bg = inspectBackground(v, currentBg);
        boolean isKnownId = KNOWN_CARD_IDS.contains(idLow)
            || ("main".equals(idLow) && depth <= 4);
        boolean isFullScreen = (w >= screenW * 0.96f && h >= screenH * 0.90f);

        String action = null;
        if (!isFullScreen && bg.hasSolidColor && Color.alpha(bg.color) >= 120) {
            if (isKnownId) {
                action = "MATCH-ID";
            } else if (!shouldSkipByTypeOrId(v, idLow)) {
                float dpW = pxToDp(v, w);
                float dpH = pxToDp(v, h);
                boolean isExpandedCard = (dpW >= 180f && dpH >= 120f);
                boolean isVerticalPill = (dpW >= 36f && dpW <= 120f && dpH >= 120f && h > w * 1.6f);
                boolean isFloatingPillButton = (depth >= 1
                    && dpW >= 36f && dpW <= 140f
                    && dpH >= 36f && dpH <= 76f);
                if (isExpandedCard || isVerticalPill) {
                    if (v instanceof ViewGroup || isPlainBackgroundView(v)) {
                        action = isVerticalPill ? "MATCH-PILL" : "MATCH-CARD";
                    }
                } else if (isFloatingPillButton) {
                    // Only blur standalone small pills/buttons outside an already-blurred main card.
                    if (v instanceof ViewGroup || v instanceof ImageButton || isPlainBackgroundView(v)) {
                        action = "MATCH-BTN";
                    }
                }
            }
        }

        if (action != null) {
            if (applyVolumeBlur(v, bg, w, h, "MATCH-PILL".equals(action) || "MATCH-BTN".equals(action))) {
                matchedCount[0]++;
                appendLine(logBuf, depth, cls, id, v, action, bg, Color.alpha(bg.color));
                // If this was a dedicated background leaf View inside a FrameLayout/container,
                // mark siblings so we don't recurse into slider tracks drawn on top of it.
                if (!(v instanceof ViewGroup) && (pxToDp(v, w) >= 180f || pxToDp(v, h) >= 120f)) {
                    protectSiblings(v, protectedParents);
                }
                return;
            }
        }

        if (depth <= 7 && (bg.hasSolidColor || isKnownId || depth <= 2)) {
            appendLine(logBuf, depth, cls, id, v, "-", bg, bg.hasSolidColor ? Color.alpha(bg.color) : 0);
        }

        if (v instanceof ViewGroup && depth < 12) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                traverseAndApply(vg.getChildAt(i), depth + 1, screenW, screenH,
                    protectedParents, logBuf, matchedCount, sawCompose);
            }
        }
    }

    private static void protectSiblings(View v, Set<View> protectedParents) {
        if (v.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) v.getParent();
            for (int i = 0; i < parent.getChildCount(); i++) {
                View sibling = parent.getChildAt(i);
                if (sibling != v) {
                    protectedParents.add(sibling);
                }
            }
        }
    }

    private static boolean shouldSkipByTypeOrId(View v, String idLow) {
        if (v instanceof SeekBar || v instanceof ProgressBar
                || v instanceof TextView || v instanceof CompoundButton) {
            return true;
        }
        if (v instanceof ImageView && !(v instanceof ImageButton)) {
            return true;
        }
        for (int i = 0; i < SKIP_ID_SUBSTRINGS.length; i++) {
            if (idLow.contains(SKIP_ID_SUBSTRINGS[i])) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPlainBackgroundView(View v) {
        return !(v instanceof ImageView)
            && !(v instanceof TextView)
            && !(v instanceof ProgressBar)
            && !(v instanceof CompoundButton);
    }

    private static boolean applyVolumeBlur(View v, BgInfo bg, int w, int h, boolean pillHint) {
        try {
            Object vri = XposedHelpers.callMethod(v, "getViewRootImpl");
            if (vri == null) return false;
            Drawable blur = (Drawable) XposedHelpers.callMethod(vri, "createBackgroundBlurDrawable");
            if (blur == null) return false;

            int tint = isDarkColor(bg.color) ? TINT_DARK : TINT_LIGHT;
            XposedHelpers.callMethod(blur, "setBlurRadius", BLUR_RADIUS);
            XposedHelpers.callMethod(blur, "setColor", tint);

            BlurState state = new BlurState();
            state.blurDrawable = blur;
            state.tint = tint;
            state.lastW = w;
            state.lastH = h;

            if (bg.radii != null) {
                state.autoPillRadius = false;
                state.tl = bg.radii[0];
                state.tr = bg.radii[1];
                state.bl = bg.radii[2];
                state.br = bg.radii[3];
                setBlurCornerRadii(blur, state.tl, state.tr, state.bl, state.br);
            } else if (bg.hasUniformRadius && bg.uniformRadius > 0f) {
                state.autoPillRadius = false;
                state.tl = state.tr = state.bl = state.br = bg.uniformRadius;
                XposedHelpers.callMethod(blur, "setCornerRadius", bg.uniformRadius);
            } else if (bg.isOval || pillHint) {
                state.autoPillRadius = true;
                float r = Math.min(w, h) / 2f;
                state.tl = state.tr = state.bl = state.br = r;
                XposedHelpers.callMethod(blur, "setCornerRadius", r);
            } else {
                state.autoPillRadius = false;
                float r = dp(v, DEFAULT_CORNER_DP);
                state.tl = state.tr = state.bl = state.br = r;
                XposedHelpers.callMethod(blur, "setCornerRadius", r);
            }

            sBlurStates.put(v, state);
            v.setBackground(blur);
            return true;
        } catch (Throwable t) {
            XposedBridge.log("PopupBlur: applyVolumeBlur failed on " + v.getClass().getName() + ": " + t.getMessage());
            return false;
        }
    }

    private static void updateBlurCorners(View v, BlurState state, int w, int h) {
        try {
            state.lastW = w;
            state.lastH = h;
            if (state.autoPillRadius) {
                float r = Math.min(w, h) / 2f;
                if (Math.abs(r - state.tl) > 1f) {
                    state.tl = state.tr = state.bl = state.br = r;
                    XposedHelpers.callMethod(state.blurDrawable, "setCornerRadius", r);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void setBlurCornerRadii(Drawable blur, float tl, float tr, float bl, float br) {
        try {
            XposedHelpers.callMethod(blur, "setCornerRadius", tl, tr, bl, br);
        } catch (Throwable t) {
            float avg = (tl + tr + bl + br) / 4f;
            XposedHelpers.callMethod(blur, "setCornerRadius", avg);
        }
    }

    private static boolean isBlurDrawable(Drawable d) {
        return d != null && d.getClass().getName().endsWith("BackgroundBlurDrawable");
    }

    private static BgInfo inspectBackground(View v, Drawable d) {
        BgInfo info = new BgInfo();
        if (d == null) return info;
        if (isBlurDrawable(d)) {
            info.isAlreadyBlur = true;
            info.drawableName = "BackgroundBlurDrawable";
            return info;
        }
        info.drawableName = d.getClass().getSimpleName();
        unwrapDrawable(d, info, 0);
        return info;
    }

    private static void unwrapDrawable(Drawable d, BgInfo info, int depth) {
        if (d == null || depth > 5) return;
        if (d instanceof StateListDrawable) {
            unwrapDrawable(d.getCurrent(), info, depth + 1);
            return;
        }
        if (d instanceof InsetDrawable) {
            unwrapDrawable(((InsetDrawable) d).getDrawable(), info, depth + 1);
            return;
        }
        if (d instanceof DrawableWrapper) {
            unwrapDrawable(((DrawableWrapper) d).getDrawable(), info, depth + 1);
            return;
        }
        if (d instanceof RippleDrawable) {
            RippleDrawable rd = (RippleDrawable) d;
            if (rd.getNumberOfLayers() > 0) {
                unwrapDrawable(rd.getDrawable(0), info, depth + 1);
            }
            return;
        }
        if (d instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) d;
            int n = ld.getNumberOfLayers();
            for (int i = 0; i < n; i++) {
                unwrapDrawable(ld.getDrawable(i), info, depth + 1);
                if (info.hasSolidColor && Color.alpha(info.color) >= 120) {
                    return;
                }
            }
            return;
        }
        if (d instanceof ColorDrawable) {
            info.color = ((ColorDrawable) d).getColor();
            info.hasSolidColor = Color.alpha(info.color) > 0;
            info.drawableName = "ColorDrawable";
            return;
        }
        if (d instanceof GradientDrawable) {
            GradientDrawable gd = (GradientDrawable) d;
            info.drawableName = "GradientDrawable";
            try {
                if (gd.getShape() == GradientDrawable.OVAL) {
                    info.isOval = true;
                }
            } catch (Throwable ignored) {}
            try {
                ColorStateList csl = gd.getColor();
                if (csl != null) {
                    info.color = csl.getDefaultColor();
                    info.hasSolidColor = Color.alpha(info.color) > 0;
                } else {
                    int[] colors = gd.getColors();
                    if (colors != null && colors.length > 0) {
                        info.color = colors[0];
                        info.hasSolidColor = Color.alpha(info.color) > 0;
                    }
                }
            } catch (Throwable ignored) {}
            if (!info.hasSolidColor) {
                // Fallback for ROMs where getColor() is null on XML solid fills.
                try {
                    Field f = GradientDrawable.class.getDeclaredField("mFillPaint");
                    f.setAccessible(true);
                    Object paint = f.get(gd);
                    if (paint != null) {
                        Method m = paint.getClass().getMethod("getColor");
                        int c = (Integer) m.invoke(paint);
                        if (Color.alpha(c) > 0) {
                            info.color = c;
                            info.hasSolidColor = true;
                        }
                    }
                } catch (Throwable ignored) {}
            }
            try {
                float[] r = gd.getCornerRadii();
                if (r != null && r.length == 8) {
                    float tl = r[0], tr = r[2], br = r[4], bl = r[6];
                    if (tl > 0f || tr > 0f || bl > 0f || br > 0f) {
                        // GradientDrawable is [TLx,TLy,TRx,TRy,BRx,BRy,BLx,BLy];
                        // BackgroundBlurDrawable.setCornerRadius is (TL, TR, BL, BR).
                        info.radii = new float[]{tl, tr, bl, br};
                    }
                } else {
                    float cr = gd.getCornerRadius();
                    if (cr > 0f) {
                        info.hasUniformRadius = true;
                        info.uniformRadius = cr;
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private static boolean isDarkColor(int color) {
        double lum = (0.299 * Color.red(color)
            + 0.587 * Color.green(color)
            + 0.114 * Color.blue(color)) / 255.0;
        return lum < 0.55;
    }

    private static String getWindowTitle(View v) {
        if (v.getLayoutParams() instanceof WindowManager.LayoutParams) {
            CharSequence t = ((WindowManager.LayoutParams) v.getLayoutParams()).getTitle();
            return t != null ? t.toString() : "?";
        }
        return "?";
    }

    private static String getEntryName(View v) {
        try {
            int id = v.getId();
            if (id != View.NO_ID) {
                Resources res = v.getResources();
                if (res != null) {
                    return res.getResourceEntryName(id);
                }
            }
        } catch (Throwable ignored) {}
        return "-";
    }

    private static float dp(View v, float dp) {
        return dp * v.getResources().getDisplayMetrics().density;
    }

    private static float pxToDp(View v, int px) {
        float d = v.getResources().getDisplayMetrics().density;
        return d > 0f ? px / d : px;
    }

    private static void appendLine(
            StringBuilder sb,
            int depth,
            String cls,
            String id,
            View v,
            String tag,
            BgInfo bg,
            int alpha) {
        if (sb.length() > 8000) return;
        sb.append("  ").append(depth)
            .append(' ').append(cls)
            .append(" id=").append(id)
            .append(" [").append(v.getLeft()).append(',').append(v.getTop())
            .append(' ').append(v.getWidth()).append('x').append(v.getHeight()).append(']')
            .append(" tag=").append(tag);
        if (bg != null) {
            sb.append(" bg=").append(bg.drawableName);
            if (bg.hasSolidColor) {
                sb.append(" col=#").append(Integer.toHexString(bg.color))
                    .append(" a=").append(alpha);
            }
            if (bg.hasUniformRadius) {
                sb.append(" r=").append((int) bg.uniformRadius);
            } else if (bg.radii != null) {
                sb.append(" r=[").append((int) bg.radii[0]).append(',')
                    .append((int) bg.radii[1]).append(',')
                    .append((int) bg.radii[2]).append(',')
                    .append((int) bg.radii[3]).append(']');
            } else if (bg.isOval) {
                sb.append(" oval");
            }
        }
        sb.append('\n');
    }
}
