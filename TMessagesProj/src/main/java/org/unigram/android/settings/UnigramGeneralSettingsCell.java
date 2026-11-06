package org.unigram.android.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.Switch;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;

public final class UnigramGeneralSettingsCell extends FrameLayout implements Theme.Colorable {
    private final TextView titleView;
    private final TextView detailView;
    private final TextView valueView;
    private final Switch switchView;
    private final ImageView iconView;
    private final Theme.ResourcesProvider resourcesProvider;
    private boolean divider;
    private boolean valueBelow;
    private int headerHeight;

    UnigramGeneralSettingsCell(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setWillNotDraw(false);
        setFocusable(true);

        titleView = textView(context, 16, Theme.key_windowBackgroundWhiteBlackText);
        titleView.setSingleLine(false);
        titleView.setMaxLines(Integer.MAX_VALUE);
        addView(titleView);

        detailView = textView(context, 13, Theme.key_windowBackgroundWhiteGrayText2);
        detailView.setSingleLine(false);
        detailView.setMaxLines(Integer.MAX_VALUE);
        addView(detailView);

        valueView = textView(context, 16, Theme.key_windowBackgroundWhiteValueText);
        valueView.setSingleLine(false);
        valueView.setMaxLines(Integer.MAX_VALUE);
        addView(valueView);

        switchView = new Switch(context, resourcesProvider);
        switchView.setColors(Theme.key_switchTrack, Theme.key_switchTrackChecked,
                Theme.key_windowBackgroundWhite, Theme.key_windowBackgroundWhite);
        switchView.setFocusable(false);
        addView(switchView);

        iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iconView.setColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon, resourcesProvider), PorterDuff.Mode.SRC_IN);
        iconView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        iconView.setVisibility(GONE);
        addView(iconView);
    }

    private TextView textView(Context context, int size, int colorKey) {
        TextView result = new TextView(context);
        result.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size);
        result.setTextColor(Theme.getColor(colorKey, resourcesProvider));
        result.setGravity((LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.TOP);
        result.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return result;
    }

    void setData(CharSequence title, CharSequence detail, CharSequence value,
                 boolean checked, boolean toggle, boolean divider, boolean enabled) {
        titleView.setText(title);
        detailView.setText(detail);
        detailView.setVisibility(TextUtils.isEmpty(detail) ? GONE : VISIBLE);
        valueView.setText(value);
        valueView.setVisibility(!toggle && !TextUtils.isEmpty(value) ? VISIBLE : GONE);
        switchView.setVisibility(toggle ? VISIBLE : GONE);
        switchView.setChecked(checked, isAttachedToWindow());
        this.divider = divider;
        setEnabled(enabled);
        requestLayout();
        invalidate();
    }

    void setChecked(boolean checked) {
        switchView.setChecked(checked, true);
    }

    void setIcon(int icon) {
        iconView.setImageResource(icon);
        iconView.setVisibility(icon == 0 ? GONE : VISIBLE);
    }

    @Override
    public void updateColors() {
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider));
        detailView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourcesProvider));
        valueView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteValueText, resourcesProvider));
        iconView.setColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon, resourcesProvider), PorterDuff.Mode.SRC_IN);
        invalidate();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        switchView.setEnabled(enabled);
        setAlpha(enabled ? 1.0f : 0.5f);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int side = AndroidUtilities.dp(21);
        int gap = AndroidUtilities.dp(14);
        int iconSpace = iconView.getVisibility() == VISIBLE ? AndroidUtilities.dp(48) : 0;
        int contentWidth = Math.max(1, width - side * 2 - iconSpace);
        int reserved = 0;
        valueBelow = false;

        if (iconView.getVisibility() == VISIBLE) {
            int iconSize = AndroidUtilities.dp(24);
            iconView.measure(MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY));
        }

        if (switchView.getVisibility() == VISIBLE) {
            switchView.measure(MeasureSpec.makeMeasureSpec(AndroidUtilities.dp(37), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(AndroidUtilities.dp(40), MeasureSpec.EXACTLY));
            reserved = switchView.getMeasuredWidth() + gap;
        } else if (valueView.getVisibility() == VISIBLE) {
            valueView.measure(MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            titleView.measure(MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            valueBelow = titleView.getLineCount() > 1 || valueView.getLineCount() > 1
                    || titleView.getMeasuredWidth() + gap + valueView.getMeasuredWidth() > contentWidth;
            if (!valueBelow) {
                reserved = valueView.getMeasuredWidth() + gap;
            }
        }

        int textWidth = Math.max(1, contentWidth - reserved);
        titleView.measure(MeasureSpec.makeMeasureSpec(textWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        if (detailView.getVisibility() == VISIBLE) {
            detailView.measure(MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        }

        headerHeight = titleView.getMeasuredHeight();
        if (switchView.getVisibility() == VISIBLE) {
            headerHeight = Math.max(headerHeight, switchView.getMeasuredHeight());
        } else if (valueView.getVisibility() == VISIBLE && !valueBelow) {
            headerHeight = Math.max(headerHeight, valueView.getMeasuredHeight());
        }
        if (iconView.getVisibility() == VISIBLE) {
            headerHeight = Math.max(headerHeight, iconView.getMeasuredHeight());
        }
        int vertical = AndroidUtilities.dp(10);
        int detailGap = detailView.getVisibility() == VISIBLE ? AndroidUtilities.dp(2) : 0;
        int valueHeight = valueBelow ? AndroidUtilities.dp(4) + valueView.getMeasuredHeight() : 0;
        int textHeight = headerHeight + valueHeight + detailGap
                + (detailView.getVisibility() == VISIBLE ? detailView.getMeasuredHeight() : 0);
        int height = Math.max(AndroidUtilities.dp(50), vertical * 2 + textHeight) + (divider ? 1 : 0);
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int side = AndroidUtilities.dp(21);
        int textSide = side + (iconView.getVisibility() == VISIBLE ? AndroidUtilities.dp(48) : 0);
        int valueHeight = valueBelow ? AndroidUtilities.dp(4) + valueView.getMeasuredHeight() : 0;
        int detailHeight = detailView.getVisibility() == VISIBLE
                ? AndroidUtilities.dp(2) + detailView.getMeasuredHeight() : 0;
        int contentTop = (getMeasuredHeight() - (divider ? 1 : 0)
                - headerHeight - valueHeight - detailHeight) / 2;
        int titleTop = contentTop + (headerHeight - titleView.getMeasuredHeight()) / 2;
        int textLeft = LocaleController.isRTL ? width - textSide - titleView.getMeasuredWidth() : textSide;
        titleView.layout(textLeft, titleTop,
                textLeft + titleView.getMeasuredWidth(), titleTop + titleView.getMeasuredHeight());

        if (iconView.getVisibility() == VISIBLE) {
            int iconLeft = LocaleController.isRTL ? width - side - iconView.getMeasuredWidth() : side;
            int iconTop = contentTop + (headerHeight - iconView.getMeasuredHeight()) / 2;
            iconView.layout(iconLeft, iconTop,
                    iconLeft + iconView.getMeasuredWidth(), iconTop + iconView.getMeasuredHeight());
        }

        if (switchView.getVisibility() == VISIBLE) {
            int switchLeft = LocaleController.isRTL ? side : width - side - switchView.getMeasuredWidth();
            int switchTop = contentTop + (headerHeight - switchView.getMeasuredHeight()) / 2;
            switchView.layout(switchLeft, switchTop,
                    switchLeft + switchView.getMeasuredWidth(), switchTop + switchView.getMeasuredHeight());
        } else if (valueView.getVisibility() == VISIBLE) {
            int valueLeft = valueBelow
                    ? (LocaleController.isRTL ? width - textSide - valueView.getMeasuredWidth() : textSide)
                    : (LocaleController.isRTL ? side : width - side - valueView.getMeasuredWidth());
            int valueTop = valueBelow ? contentTop + headerHeight + AndroidUtilities.dp(4)
                    : contentTop + (headerHeight - valueView.getMeasuredHeight()) / 2;
            valueView.layout(valueLeft, valueTop,
                    valueLeft + valueView.getMeasuredWidth(), valueTop + valueView.getMeasuredHeight());
        }
        if (detailView.getVisibility() == VISIBLE) {
            int detailLeft = LocaleController.isRTL ? width - textSide - detailView.getMeasuredWidth() : textSide;
            int detailTop = contentTop + headerHeight + valueHeight + AndroidUtilities.dp(2);
            detailView.layout(detailLeft, detailTop,
                    detailLeft + detailView.getMeasuredWidth(), detailTop + detailView.getMeasuredHeight());
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (divider) {
            Paint paint = Theme.getThemePaint(Theme.key_paint_divider, resourcesProvider);
            if (paint == null) paint = Theme.dividerPaint;
            int start = AndroidUtilities.dp(21);
            canvas.drawRect(LocaleController.isRTL ? 0 : start, getHeight() - 1,
                    LocaleController.isRTL ? getWidth() - start : getWidth(), getHeight(), paint);
        }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        StringBuilder text = new StringBuilder(titleView.getText());
        if (!TextUtils.isEmpty(detailView.getText())) text.append(". ").append(detailView.getText());
        if (!TextUtils.isEmpty(valueView.getText())) text.append(": ").append(valueView.getText());
        info.setText(text);
        if (switchView.getVisibility() == VISIBLE) {
            info.setClassName("android.widget.Switch");
            AccessibilityNodeInfoCompat infoCompat = AccessibilityNodeInfoCompat.wrap(info);
            infoCompat.setCheckable(true);
            infoCompat.setChecked(switchView.isChecked());
        }
    }

    public static final class Factory extends UItem.UItemFactory<UnigramGeneralSettingsCell> {
        static {
            setup(new Factory());
        }

        @Override
        public UnigramGeneralSettingsCell createView(Context context, RecyclerListView listView,
                                                int currentAccount, int classGuid,
                                                Theme.ResourcesProvider resourcesProvider) {
            return new UnigramGeneralSettingsCell(context, resourcesProvider);
        }

        @Override
        public void bindView(View view, UItem item, boolean divider, UniversalAdapter adapter,
                             UniversalRecyclerView listView) {
            view.setId(item.id);
            ((UnigramGeneralSettingsCell) view).setIcon(item.iconResId);
            ((UnigramGeneralSettingsCell) view).setData(item.text, item.subtext, item.textValue,
                    item.checked, item.intValue == 1, divider, item.enabled);
        }

        public static UItem of(int id, CharSequence title, CharSequence detail, CharSequence value,
                               boolean checked, boolean toggle, boolean enabled) {
            UItem item = UItem.ofFactory(Factory.class);
            item.id = id;
            item.text = title;
            item.subtext = detail;
            item.textValue = value;
            item.checked = checked;
            item.intValue = toggle ? 1 : 0;
            item.enabled = enabled;
            return item;
        }

        public static UItem button(int id, CharSequence title) {
            return button(id, title, null);
        }

        public static UItem button(int id, CharSequence title, CharSequence value) {
            return of(id, title, null, value, false, false, true);
        }

        public static UItem button(int id, int icon, CharSequence title) {
            UItem item = button(id, title);
            item.iconResId = icon;
            return item;
        }

        public static UItem check(int id, CharSequence title) {
            return of(id, title, null, null, false, true, true);
        }

        public static UItem check(int id, CharSequence title, CharSequence detail) {
            return of(id, title, detail, null, false, true, true);
        }
    }
}
