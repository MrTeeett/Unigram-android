package org.unigram.android.settings;

import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;

import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.telegram.tlgen.*;

public final class UnigramChatHooks {
    private static final Pattern ZALGO = Pattern.compile("\\p{M}{4}");
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    private UnigramChatHooks() {}

    private static final android.graphics.Paint ONLINE_PAINT = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private static final android.graphics.Path ONLINE_CLIP = new android.graphics.Path();

    public static void drawAvatar(android.graphics.Canvas canvas, org.telegram.messenger.ImageReceiver image,
            TLGen_User user, int account, org.telegram.ui.ActionBar.Theme.ResourcesProvider theme) {
        int color = UnigramPresence.avatarColor(user, account, theme);
        if (color == 0) {
            image.draw(canvas);
            return;
        }
        float radius = org.telegram.messenger.AndroidUtilities.dp(7);
        float x = image.getImageX2() - radius;
        float y = image.getImageY2() - radius;
        ONLINE_CLIP.reset();
        ONLINE_CLIP.addCircle(x, y, radius, android.graphics.Path.Direction.CW);
        ONLINE_CLIP.setFillType(android.graphics.Path.FillType.INVERSE_WINDING);
        canvas.save();
        canvas.clipPath(ONLINE_CLIP);
        image.draw(canvas);
        canvas.restore();
        ONLINE_PAINT.setColor(color);
        canvas.drawCircle(x, y, radius - org.telegram.messenger.AndroidUtilities.dp(2), ONLINE_PAINT);
    }

    public static int hashtagSearchPage(boolean channel) {
        return UnigramChatSettings.integerForDisplay(channel ? "SearchHashtagDefaultPageChannel" : "SearchHashtagDefaultPageChat");
    }

    public static String time(long milliseconds) {
        if (!UnigramChatSettings.boolForDisplay("showSeconds")) {
            return LocaleController.getInstance().getFormatterDay().format(milliseconds);
        }
        return LocaleController.getInstance().getFormatterDayWithSeconds().format(milliseconds);
    }

    public static String editedLabel() {
        if (UnigramChatSettings.boolForDisplay("UseEditedIcon")) return "✎";
        String label = UnigramChatSettings.textForDisplay("CustomEditedMessage");
        return label.isEmpty() ? LocaleController.getString(R.string.EditedMessage) : label;
    }

    public static String forwardLabel(MessageObject message, String label) {
        if (!UnigramChatSettings.boolForDisplay("DateOfForwardedMsg") || message.messageOwner == null
                || message.messageOwner.fwd_from == null || message.messageOwner.fwd_from.date == 0) {
            return label;
        }
        int date = message.messageOwner.fwd_from.date;
        String day = LocaleController.formatDate(date);
        String time = time(date * 1000L);
        return label + " · " + day + (day.equals(time) ? "" : " " + time);
    }

    public static CharSequence filterZalgo(CharSequence text) {
        if (!UnigramChatSettings.boolForDisplay("ZalgoFilter") || TextUtils.isEmpty(text)
                || text.length() < 4 || text.length() > 2048 || !ZALGO.matcher(text).find()) {
            return text;
        }
        if (!(text instanceof Spannable)) return MARKS.matcher(text).replaceAll("");
        SpannableStringBuilder result = new SpannableStringBuilder(text);
        Matcher matcher = MARKS.matcher(text);
        ArrayList<int[]> ranges = new ArrayList<>();
        while (matcher.find()) ranges.add(new int[]{matcher.start(), matcher.end()});
        for (int i = ranges.size() - 1; i >= 0; i--) {
            int[] range = ranges.get(i);
            result.delete(range[0], range[1]);
        }
        return result;
    }
}
