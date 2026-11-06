package org.unigram.android.settings;

import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.View;

public final class UnigramFolderIcon {
    private final View view;
    private String currentEmoticon;
    private String lastEmoticon;
    private Drawable icon;
    private Drawable outgoing;
    private Drawable incoming;
    private float lastX;
    private float fromX;
    private boolean animateX;
    private boolean animateIcon;

    public UnigramFolderIcon(View view) {
        this.view = view;
    }

    private Drawable drawable(String emoticon, int color) {
        Drawable result = view.getResources().getDrawable(FolderIconHelper.getTabIcon(emoticon)).mutate();
        int size = FolderIconHelper.getIconWidth();
        result.setBounds(0, 0, size, size);
        result.setTint(color);
        return result;
    }

    public void draw(Canvas canvas, String emoticon, boolean defaultTab, int tabWidth, int color, float progress) {
        if (UnigramGeneralSettings.integer("TabTitleType") == 0) return;
        if (!TextUtils.equals(emoticon, currentEmoticon) || icon == null) {
            currentEmoticon = emoticon;
            icon = drawable(defaultTab ? "\uD83D\uDCAC" : emoticon, color);
        }
        icon.setTint(color);
        int x = (int) ((view.getMeasuredWidth() - tabWidth) / 2f);
        if (animateX) x = (int) (x * progress + fromX * (1f - progress));
        int y = (view.getMeasuredHeight() - FolderIconHelper.getIconWidth()) / 2;
        if (animateIcon) {
            drawAt(canvas, outgoing, x, y, 1f - progress);
            drawAt(canvas, incoming, x, y, progress);
        } else {
            drawAt(canvas, icon, x, y, 1f);
        }
        lastEmoticon = currentEmoticon;
        lastX = x;
    }

    private static void drawAt(Canvas canvas, Drawable drawable, int x, int y, float opacity) {
        if (drawable == null) return;
        int alpha = drawable.getAlpha();
        canvas.save();
        canvas.translate(x, y);
        drawable.setAlpha((int) (alpha * opacity));
        drawable.draw(canvas);
        canvas.restore();
        drawable.setAlpha(alpha);
    }

    public boolean animateChange(String emoticon, int tabWidth, int color) {
        if (UnigramGeneralSettings.integer("TabTitleType") == 0) return false;
        boolean changed = false;
        int x = (int) ((view.getMeasuredWidth() - tabWidth) / 2f);
        if (x != lastX) {
            animateX = true;
            fromX = lastX;
            changed = true;
        }
        if (lastEmoticon != null && !TextUtils.equals(emoticon, lastEmoticon)) {
            outgoing = drawable(lastEmoticon, color);
            incoming = drawable(emoticon, color);
            animateIcon = true;
            changed = true;
        }
        return changed;
    }

    public void resetAnimation() {
        animateX = false;
        animateIcon = false;
        outgoing = incoming = null;
    }
}
