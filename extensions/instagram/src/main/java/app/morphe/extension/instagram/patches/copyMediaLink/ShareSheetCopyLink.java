/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.copyMediaLink;

import static app.morphe.extension.instagram.utils.IgStr.str;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.instagram.constants.UI;
import app.morphe.extension.instagram.entity.MediaData;
import app.morphe.extension.instagram.utils.Pref;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.ui.Dim;

public class ShareSheetCopyLink {

    // direct_private_share_bottom_control_container (Instagram 435.0.0.37.76):
    // hosts the external share options strip (copy link / share icons).
    private static final int BOTTOM_CONTROLS_ID = 0x7f0b12b2;

    // direct_private_share_recipients_recycler_view era id; only used as a
    // last-resort anchor when the bottom container cannot be located.
    private static final int RECIPIENTS_RV_ID = 0x7f0b129b;

    private static final String ROW_TAG = "piko_share_sheet_copy_link";

    private static final String MEDIA_CLASS = "com.instagram.feed.media.Media";
    private static final String SESSION_CLASS = "com.instagram.common.session.UserSession";

    // When media cannot be resolved at row-insert time (lazy fields are still
    // null), retry a few times so galleries still get the dual-button layout.
    private static final int MAX_RESOLVE_RETRIES = 3;
    private static final long RESOLVE_RETRY_DELAY_MS = 800L;

    /**
     * Post id -> carousel slide on screen when the share sheet was opened.
     * Written by the share-funnel hook (both the parent post id and the
     * resolved child id map to the same index) and read at copy time.
     */
    private static final java.util.LinkedHashMap<String, Integer> LAST_SHARE_INDEX =
            new java.util.LinkedHashMap<>();

    private static Object readField(Object instance, String name) {
        try {
            Class<?> clazz = instance.getClass();
            while (clazz != null) {
                for (Field field : clazz.getDeclaredFields()) {
                    if (field.getName().equals(name)) {
                        field.setAccessible(true);
                        return field.get(instance);
                    }
                }
                clazz = clazz.getSuperclass();
            }
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink readField " + name, e);
        }
        return null;
    }

    /**
     * Finds every field of {@code type} declared on the instance's class
     * hierarchy. Obfuscated field names rotate between releases, but the
     * concrete types (Media / UserSession) are stable.
     */
    private static List<Field> fieldsOfType(Object instance, String typeName) {
        List<Field> out = new ArrayList<>();
        try {
            Class<?> clazz = instance.getClass();
            while (clazz != null) {
                for (Field field : clazz.getDeclaredFields()) {
                    if (field.getType().getName().equals(typeName)) {
                        field.setAccessible(true);
                        out.add(field);
                    }
                }
                clazz = clazz.getSuperclass();
            }
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink fieldsOfType " + typeName, e);
        }
        return out;
    }

    private static Object firstNonNull(Object instance, List<Field> fields) {
        for (Field field : fields) {
            try {
                Object value = field.get(instance);
                if (value != null) {
                    return value;
                }
            } catch (Exception e) {
                Logger.printException(() -> "ShareSheetCopyLink firstNonNull", e);
            }
        }
        return null;
    }

    /**
     * DirectShareSheetFragment inherits a readable {@code getSession()} from
     * its base fragment class (verified on 435: LX/AXi;->getSession()).
     */
    private static Object callGetSession(Object fragment) {
        try {
            Class<?> clazz = fragment.getClass();
            while (clazz != null) {
                for (Method method : clazz.getDeclaredMethods()) {
                    if (method.getName().equals("getSession")
                            && method.getParameterCount() == 0) {
                        method.setAccessible(true);
                        return method.invoke(fragment);
                    }
                }
                clazz = clazz.getSuperclass();
            }
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink callGetSession", e);
        }
        return null;
    }

    private static Object resolveSession(Object fragment) {
        Object session = callGetSession(fragment);
        if (session == null) {
            session = firstNonNull(fragment, fieldsOfType(fragment, SESSION_CLASS));
        }
        return session;
    }

    /**
     * Resolves the share-sheet media at call time.
     *
     * On 435 neither Media field is guaranteed to be assigned when the sheet
     * becomes interactive: A0Z is owned by a lazy delegate (X/PHA reads the
     * fragment arguments) and A0a comes from a nullable accessor. So after the
     * direct field scan we also probe the fragment's own model fields for a
     * parameterless method returning Media — Instagram's own pattern (the Wi6
     * holder exposes CNP()) — which survives obfuscation renames.
     */
    private static Object resolveMedia(Object fragment) {
        List<Field> mediaFields = fieldsOfType(fragment, MEDIA_CLASS);
        Object media = firstNonNull(fragment, mediaFields);
        if (media != null) {
            Logger.printInfo(() -> "ShareSheetCopyLink: media from field scan ("
                    + mediaFields.size() + " Media fields)");
            return media;
        }

        // Fallback: any non-null field exposing a no-arg method whose return
        // type is exactly Media.
        try {
            List<Field> all = new ArrayList<>();
            Class<?> clazz = fragment.getClass();
            while (clazz != null) {
                for (Field field : clazz.getDeclaredFields()) {
                    field.setAccessible(true);
                    all.add(field);
                }
                clazz = clazz.getSuperclass();
            }
            for (Field field : all) {
                Object value;
                try {
                    value = field.get(fragment);
                } catch (Exception ignored) {
                    continue;
                }
                if (value == null || value instanceof View || value instanceof Context) {
                    continue;
                }
                Class<?> valueClass = value.getClass();
                if (valueClass.getName().startsWith("java.") || valueClass.isPrimitive()) {
                    continue;
                }
                for (Method method : valueClass.getDeclaredMethods()) {
                    if (method.getParameterCount() != 0
                            || !method.getReturnType().getName().equals(MEDIA_CLASS)) {
                        continue;
                    }
                    try {
                        method.setAccessible(true);
                        Object result = method.invoke(value);
                        Logger.printInfo(() -> "ShareSheetCopyLink: accessor "
                                + valueClass.getName() + "." + method.getName()
                                + "() -> " + (result != null ? "media" : "null"));
                        if (result != null) {
                            return result;
                        }
                    } catch (Throwable t) {
                        Logger.printInfo(() -> "ShareSheetCopyLink: accessor "
                                + valueClass.getName() + "." + method.getName()
                                + "() threw " + t);
                    }
                }
            }
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink resolveMedia fallback", e);
        }
        Logger.printInfo(() -> "ShareSheetCopyLink: media resolution failed"
                + " (Media fields=" + mediaFields.size() + ")");
        return null;
    }

    private static Object buildMediaData(Object fragment) {
        Object media = resolveMedia(fragment);
        if (media == null) {
            return null;
        }
        Object session = resolveSession(fragment);
        if (session == null) {
            Logger.printInfo(() -> "ShareSheetCopyLink: session unresolved");
            return null;
        }
        try {
            return new MediaData(media, (com.instagram.common.session.UserSession) session);
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink MediaData ctor", e);
            return null;
        }
    }

    private static int safeCarouselSize(Object mediaData) {
        try {
            return ((MediaData) mediaData).getCarouselSize();
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink getCarouselSize", e);
            return -1;
        }
    }

    /**
     * Entry hook on Instagram's share funnel: called with the (parent) media
     * and the carousel slide on screen at the moment the share sheet opens.
     * Records the slide so "copy current media link" copies what the user is
     * actually looking at, not always the first slide. Must never throw: a
     * failure here would break the stock share flow.
     */
    public static void onShareRequested(Object mediaObject, int index) {
        if (mediaObject == null || index < 0) {
            return;
        }
        if (!Pref.copyMediaLink() && !Pref.shareSheetCopyLink()) {
            return;
        }
        try {
            MediaData mediaData = new MediaData(mediaObject, null);
            String parentKey = mediaData.getPostID();
            synchronized (LAST_SHARE_INDEX) {
                LAST_SHARE_INDEX.put(parentKey, index);
                // Instagram's funnel resolves the current child before the
                // sheet opens; depending on surface, the sheet's own media is
                // either that child or the parent - key both.
                String childKey = mediaData.getMediaAt(index).getPostID();
                if (childKey != null && !childKey.equals(parentKey)) {
                    LAST_SHARE_INDEX.put(childKey, index);
                }
                if (LAST_SHARE_INDEX.size() > 64) {
                    // cheap trim: drop oldest quarter. Iterator.remove() is
                    // legal only after next() — calling remove() first throws
                    // IllegalStateException (which, with the library's
                    // DEBUG_TOAST_ON_ERROR debug flag on, surfaced as a toast
                    // on every eager funnel call past the cap).
                    int drop = LAST_SHARE_INDEX.size() / 4;
                    java.util.Iterator<String> it = LAST_SHARE_INDEX.keySet().iterator();
                    for (int i = 0; i < drop && it.hasNext(); i++) {
                        it.next();
                        it.remove();
                    }
                }
            }
            Logger.printInfo(() -> "ShareSheetCopyLink: share on slide " + index
                    + " of post " + parentKey);
        } catch (Throwable t) {
            Logger.printException(() -> "ShareSheetCopyLink onShareRequested", t);
        }
    }

    /**
     * Which carousel slide should "copy current media link" use?
     * 1. If the sheet's media IS a carousel child (its own id appears in the
     *    list), that position is the slide the user was shown.
     * 2. Otherwise fall back to the slide recorded by the share-funnel hook
     *    (covers sheets holding the parent media).
     * 3. Otherwise 0 (previous behavior).
     */
    private static int currentIndexOf(MediaData data) {
        try {
            int size = data.getCarouselSize();
            if (size <= 1) {
                return 0;
            }
            String ownKey = data.getPostID();
            for (int i = 0; i < size; i++) {
                String candidate = data.getMediaAt(i).getPostID();
                if (candidate != null && candidate.equals(ownKey)) {
                    return i;
                }
            }
            Integer recorded;
            synchronized (LAST_SHARE_INDEX) {
                recorded = LAST_SHARE_INDEX.get(ownKey);
            }
            if (recorded != null && recorded >= 0 && recorded < size) {
                final int viaTracker = recorded;
                Logger.printInfo(() -> "ShareSheetCopyLink: current slide via share hook: "
                        + viaTracker);
                return recorded;
            }
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink currentIndexOf", e);
        }
        Logger.printInfo(() -> "ShareSheetCopyLink: current slide unresolved, using first");
        return 0;
    }

    /**
     * Called right after DirectShareSheetFragment.onViewCreated() invokes its
     * super. Fields are assigned later in onViewCreated, so the actual row
     * insertion is posted to run after the method completes.
     */
    /**
     * Hides the "Muse" action tile in the share sheet's bottom strip (452:
     * Meta AI's Add-Yours prompts row, server-fed via MuseSharePromptsQuery).
     * The tile is data-driven and loads after the sheet opens, so retries a
     * few times. Gated on the Disable Meta AI toggle.
     */
    public static void hideMuseTile(Object fragment, View view) {
        try {
            if (!(view instanceof ViewGroup)) {
                return;
            }
            Logger.printInfo(() -> "ShareSheetCopyLink: hideMuseTile gate disableMetaAi=" + Pref.disableMetaAi());
            if (!Pref.disableMetaAi()) {
                return;
            }
            final ViewGroup root = (ViewGroup) view;
            final int[] attempt = {0};
            Runnable task = new Runnable() {
                @Override
                public void run() {
                    try {
                        hideMuseTileAllWindows(root);
                        // Retry the FULL window: the strip renders late, so an
                        // early success (the invisible flat twin) must not
                        // stop the passes.
                        if (attempt[0]++ < 40) {
                            if (attempt[0] == 40) {
                                dumpTree(root, 0);
                            }
                            root.postDelayed(this, 500);
                        }
                    } catch (Exception e) {
                        Logger.printException(() -> "ShareSheetCopyLink hideMuseTile pass", e);
                    }
                }
            };
            root.post(task);
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink hideMuseTile", e);
        }
    }

    /**
     * The visible action strip can live in a separate dialog window, so walk every
     * attached window root, not just the fragment view. Falls back to the fragment
     * root when reflection is blocked.
     */
    @SuppressWarnings("unchecked")
    private static boolean hideMuseTileAllWindows(ViewGroup fallbackRoot) {
        boolean any = false;
        java.util.List<android.view.View> roots = null;
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getDeclaredMethod("getInstance").invoke(null);
            // Meta-reflection: the caller becomes java.lang.reflect, bypassing
            // the hidden-API restriction on mViews.
            java.lang.reflect.Method metaGetField = Class.class.getDeclaredMethod("getDeclaredField", String.class);
            java.lang.reflect.Field f = (java.lang.reflect.Field) metaGetField.invoke(wmg, "mViews");
            f.setAccessible(true);
            roots = (java.util.List<android.view.View>) f.get(inst);
        } catch (Throwable t) {
            Logger.printException(() -> "ShareSheetCopyLink all-windows lookup failed", t);
        }
        if (roots != null) {
            for (android.view.View v : roots) {
                if (v instanceof ViewGroup && v.isAttachedToWindow()) {
                    any |= hideMuseTileDeep((ViewGroup) v);
                }
            }
        } else {
            any = hideMuseTileDeep(fallbackRoot);
        }
        return any;
    }

    /** Depth-first: find a TextView labelled "Muse" (brand name, never localized) and hide its tile. */
    private static boolean hideMuseTileDeep(ViewGroup root) {
        // Keep walking after a hit: 452 renders BOTH an invisible flat label
        // (direct child of root) and the visible strip tile in a nested
        // RoundedCornerConstraintLayout — all instances must go.
        boolean any = false;
        for (int i = 0; i < root.getChildCount(); i++) {
            android.view.View child = root.getChildAt(i);
            CharSequence desc = child.getContentDescription();
            // Strip tiles carry the label as contentDescription (icon) or text (label) —
            // hide the outermost muse-marked container, else the view itself.
            if (desc != null && desc.toString().replaceAll("[^\\p{L}\\p{N}]", "").equals("Muse")) {
                android.view.View target = child;
                android.view.ViewParent pp = child.getParent();
                while (pp instanceof android.view.View pv && pv != root
                        && pv.getContentDescription() != null
                        && pv.getContentDescription().toString().contains("Muse")) {
                    target = pv;
                    pp = pv.getParent();
                }
                target.setVisibility(android.view.View.GONE);
                Logger.printInfo(() -> "ShareSheetCopyLink: hid Muse tile (desc)");
                any = true;
            }
            if (child instanceof android.widget.TextView) {
                CharSequence text = ((android.widget.TextView) child).getText();
                if (text != null && text.toString().replaceAll("[^\\p{L}\\p{N}]", "").equals("Muse")) {
                    android.view.View tile = (android.view.View) child.getParent();
                    if (tile != null && tile != root) {
                        tile.setVisibility(android.view.View.GONE);
                    } else {
                        child.setVisibility(android.view.View.GONE);
                        for (int j = 0; j < root.getChildCount(); j++) {
                            android.view.View sib = root.getChildAt(j);
                            CharSequence d = sib.getContentDescription();
                            if (sib != child && d != null && d.toString().contains("Muse")) {
                                sib.setVisibility(android.view.View.GONE);
                            }
                        }
                    }
                    Logger.printInfo(() -> "ShareSheetCopyLink: hid Muse tile");
                    any = true;
                }
            }
            if (child instanceof ViewGroup && hideMuseTileDeep((ViewGroup) child)) {
                any = true;
            }
        }
        return any;
    }

    /** Debug: dump the sheet view tree (class / id / text / desc) when the Muse tile isn't found. */
    private static void dumpTree(ViewGroup root, int depth) {
        if (depth > 14) return;
        StringBuilder sb = new StringBuilder();
        dumpTreeInner(root, depth, sb);
        final String out = sb.toString();
        Logger.printInfo(() -> "ShareSheetCopyLink TREE:\n" + out);
    }

    private static void dumpTreeInner(android.view.View view, int depth, StringBuilder sb) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < depth; i++) line.append("  ");
        line.append(view.getClass().getName());
        if (view instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) view).getText();
            line.append(" text=").append(t);
        }
        CharSequence desc = view.getContentDescription();
        if (desc != null) line.append(" desc=").append(desc);
        String cn = view.getContentDescription() != null ? null : null;
        line.append(" id=").append(view.getId());
        sb.append(line).append('\n');
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                dumpTreeInner(g.getChildAt(i), depth + 1, sb);
            }
        }
    }

    public static void addCopyLinkRow(Object fragment, View view) {
        try {
            if (!(view instanceof ViewGroup)) {
                return;
            }
            view.post(() -> {
                try {
                    insertRow(fragment, (ViewGroup) view);
                } catch (Exception e) {
                    Logger.printException(() -> "ShareSheetCopyLink addCopyLinkRow", e);
                }
            });
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink addCopyLinkRow", e);
        }
    }

    private static void insertRow(Object fragment, ViewGroup root) {
        if (findTaggedView(root) != null) {
            return; // already injected
        }

        View anchor = findBottomControls(fragment, root);
        if (anchor == null) {
            View recyclerView = findViewByIdDeep(root, RECIPIENTS_RV_ID);
            if (recyclerView == null || !(recyclerView.getParent() instanceof ViewGroup)) {
                Logger.printInfo(() -> "ShareSheetCopyLink: no anchor view found");
                return;
            }
            anchor = recyclerView;
        }

        ViewGroup parent;
        int index;
        if (anchor.getParent() instanceof LinearLayout) {
            parent = (ViewGroup) anchor.getParent();
            index = parent.indexOfChild(anchor) + 1;
        } else if (anchor instanceof LinearLayout) {
            parent = (ViewGroup) anchor;
            index = parent.getChildCount();
        } else {
            parent = (ViewGroup) anchor;
            index = -1;
        }

        final View anchorView = anchor;
        final ViewGroup parentView = parent;
        final int insertIndex = index;
        Logger.printInfo(() -> "ShareSheetCopyLink: anchor=" + anchorView.getClass().getName()
                + " parent=" + parentView.getClass().getName() + " index=" + insertIndex);

        buildRowInto(fragment, root, parent, index, 0);
    }

    /**
     * Builds the row for the resolved media state: two side-by-side buttons
     * (copy all / copy current) for carousels, a single copy-link button
     * otherwise. When media is not yet resolvable the single-button variant is
     * inserted and retried, so a gallery can still upgrade to the dual layout.
     */
    private static void buildRowInto(Object fragment, ViewGroup root, ViewGroup parent,
                                     int index, int attempt) {
        Object mediaData = buildMediaData(fragment);
        int carouselSize = mediaData != null ? safeCarouselSize(mediaData) : -1;
        boolean dual = carouselSize > 1;

        Logger.printInfo(() -> "ShareSheetCopyLink: row variant=" + (dual ? "dual" : "single")
                + " carousel=" + carouselSize + " attempt=" + attempt);

        LinearLayout row = dual
                ? dualButtonRow(fragment, parent)
                : singleButtonRow(fragment, parent);

        row.setTag(ROW_TAG);
        parent.addView(row, index, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (!dual && attempt < MAX_RESOLVE_RETRIES) {
            final int nextAttempt = attempt + 1;
            row.postDelayed(() -> {
                try {
                    upgradeIfGallery(fragment, root, nextAttempt);
                } catch (Exception e) {
                    Logger.printException(() -> "ShareSheetCopyLink retry", e);
                }
            }, RESOLVE_RETRY_DELAY_MS);
        }
    }

    /** Replaces a single-button row with the dual layout once media resolves. */
    private static void upgradeIfGallery(Object fragment, ViewGroup root, int attempt) {
        View existing = findTaggedView(root);
        if (existing == null || !(existing.getParent() instanceof ViewGroup)) {
            return;
        }
        ViewGroup parent = (ViewGroup) existing.getParent();
        int index = parent.indexOfChild(existing);

        Object mediaData = buildMediaData(fragment);
        if (mediaData == null || safeCarouselSize(mediaData) <= 1) {
            if (attempt < MAX_RESOLVE_RETRIES) {
                final int next = attempt + 1;
                existing.postDelayed(() -> {
                    try {
                        upgradeIfGallery(fragment, root, next);
                    } catch (Exception e) {
                        Logger.printException(() -> "ShareSheetCopyLink retry", e);
                    }
                }, RESOLVE_RETRY_DELAY_MS);
            }
            return; // still unresolved (or genuinely single media): keep single row
        }

        Logger.printInfo(() -> "ShareSheetCopyLink: upgrading row to dual at attempt " + attempt);
        parent.removeView(existing);
        buildRowInto(fragment, root, parent, index, attempt);
    }

    private static LinearLayout dualButtonRow(Object fragment, ViewGroup anchorParent) {
        Context context = anchorParent.getContext();
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout current = makeButton(context, str("piko_copy_current_media_link"), true);
        current.setOnClickListener(v -> copyNow(fragment, v, false));
        row.addView(current, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout all = makeButton(context, str("piko_copy_all_media_links"), true);
        all.setOnClickListener(v -> copyNow(fragment, v, true));
        row.addView(all, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        return row;
    }

    private static LinearLayout singleButtonRow(Object fragment, ViewGroup anchorParent) {
        Context context = anchorParent.getContext();
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Dim.dp16, Dim.dp16 / 2, Dim.dp16, Dim.dp16 / 2);

        LinearLayout button = makeButton(context, str("piko_copy_media_link"), false);
        button.setPadding(0, 0, 0, 0);
        button.setOnClickListener(v -> copyNow(fragment, v, false));
        row.addView(button, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** One copy-action button: themed link icon + label, centered content. */
    private static LinearLayout makeButton(Context context, String label, boolean center) {
        LinearLayout button = new LinearLayout(context);
        button.setOrientation(LinearLayout.HORIZONTAL);
        button.setGravity(center ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        int vertPad = Dim.dp16 / 2;
        button.setPadding(Dim.dp12, vertPad, Dim.dp12, vertPad);

        ImageView icon = new ImageView(context);
        UI.setThemedIcon(icon, UI.DRAWABLE_LINK_ICON);
        button.addView(icon, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView text = new TextView(context);
        text.setText(label);
        text.setTextSize(center ? 14 : 16);
        text.setTextColor(UI.getThemedColour("igds_color_primary_text"));
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textParams.setMargins(Dim.dp12 / 2, 0, 0, 0);
        if (center) {
            textParams.gravity = Gravity.CENTER_VERTICAL;
        }
        button.addView(text, textParams);
        return button;
    }

    /** Copies straight to the clipboard; no intermediate dialog. */
    private static void copyNow(Object fragment, View v, boolean all) {
        try {
            Object mediaData = buildMediaData(fragment);
            if (mediaData == null) {
                Logger.printInfo(() -> "ShareSheetCopyLink: copyNow failed - no media/session");
                Utils.showToastShort(str("piko_fail_no_file"));
                return;
            }
            MediaData data = (MediaData) mediaData;
            String result;
            if (all) {
                StringBuilder builder = new StringBuilder();
                int size = data.getCarouselSize();
                for (int i = 0; i < size; i++) {
                    if (i > 0) {
                        builder.append('\n');
                    }
                    builder.append(data.getMediaAt(i).getMediaLink());
                }
                result = builder.toString();
            } else {
                final int currentSlide = currentIndexOf(data);
                Logger.printInfo(() -> "ShareSheetCopyLink: copying current media link for slide "
                        + currentSlide);
                result = data.getMediaAt(currentSlide).getMediaLink();
            }

            if (result == null || result.isEmpty()) {
                Logger.printInfo(() -> "ShareSheetCopyLink: copyNow - empty link (all=" + all + ")");
                Utils.showToastShort(str("piko_fail_no_file"));
                return;
            }
            Utils.setClipboard(result);
            Utils.showToastShort(str("piko_copied_media_link"));
            Logger.printInfo(() -> "ShareSheetCopyLink: copied " + result.length()
                    + " chars (all=" + all + ")");
        } catch (Exception e) {
            Logger.printException(() -> "ShareSheetCopyLink copyNow", e);
            Utils.showToastShort(str("piko_fail_no_file"));
        }
    }

    /**
     * Preferred anchor: the readable {@code bottomControlsContainer} field
     * (Instagram 435). Fallback: the view with its resource id.
     */
    private static View findBottomControls(Object fragment, ViewGroup root) {
        Object container = readField(fragment, "bottomControlsContainer");
        if (container instanceof ViewGroup) {
            return (ViewGroup) container;
        }
        View byId = findViewByIdDeep(root, BOTTOM_CONTROLS_ID);
        if (byId instanceof ViewGroup) {
            return byId;
        }
        return null;
    }

    private static View findViewByIdDeep(View view, int id) {
        if (view.getId() == id) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findViewByIdDeep(group.getChildAt(i), id);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static View findTaggedView(View view) {
        Object tag = view.getTag();
        if (tag instanceof String && ROW_TAG.equals(tag)) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findTaggedView(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
