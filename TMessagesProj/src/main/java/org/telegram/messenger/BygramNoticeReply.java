package org.telegram.messenger;

import android.util.Base64;

import org.telegram.tgnet.TLRPC;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

public record BygramNoticeReply(long id, int date, String text) {
    private static final String PREFIX = "https://byxarek.site/TEST-PROJECT/BYgram/#notice-reply/";
    private static final char MARKER = '\u2063';

    public MessageObject target(int account, long dialogId) {
        TLRPC.TL_message message = new TLRPC.TL_message();
        MessagesController controller = MessagesController.getInstance(account);
        message.id = Integer.MIN_VALUE;
        message.date = date;
        message.message = text;
        message.dialog_id = dialogId;
        message.peer_id = controller.getPeer(dialogId);
        message.from_id = controller.getPeer(UserConfig.getInstance(account).getClientUserId());
        MessageObject target = new MessageObject(account, message, false, false);
        target.bygramNoticeTarget = this;
        return target;
    }

    // Telegram reply IDs refer to real messages. An invisible entity carries the BYgram reference.
    public String appendTo(String body, ArrayList<TLRPC.MessageEntity> entities) {
        if (body == null) body = "";
        if (!body.isEmpty() && body.charAt(body.length() - 1) == MARKER) body = body.substring(0, body.length() - 1);
        String snippet = text.substring(0, text.offsetByCodePoints(0, Math.min(160, text.codePointCount(0, text.length()))));
        TLRPC.TL_messageEntityTextUrl entity = new TLRPC.TL_messageEntityTextUrl();
        entity.offset = body.length();
        entity.length = 1;
        entity.url = PREFIX + id + "/" + date + "/" + Base64.encodeToString(snippet.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        entities.add(entity);
        return body + MARKER;
    }

    static boolean isMarker(CharSequence body, TLRPC.MessageEntity entity) {
        return entity instanceof TLRPC.TL_messageEntityTextUrl && entity.url != null && entity.url.startsWith(PREFIX)
                && entity.length == 1 && entity.offset >= 0 && entity.offset == body.length() - 1
                && body.charAt(entity.offset) == MARKER;
    }

    public static BygramNoticeReply of(TLRPC.Message message) {
        return message == null || message.fwd_from != null ? null : read(message.message, message.entities);
    }

    public static BygramNoticeReply read(String body, ArrayList<TLRPC.MessageEntity> entities) {
        if (body == null || body.isEmpty() || body.charAt(body.length() - 1) != MARKER || entities == null) return null;
        for (TLRPC.MessageEntity entity : entities) {
            if (!isMarker(body, entity) || entity.url.length() > 1024) continue;
            String[] parts = entity.url.substring(PREFIX.length()).split("/", 3);
            if (parts.length != 3) continue;
            try {
                long id = Long.parseLong(parts[0]);
                int date = Integer.parseInt(parts[1]);
                if (id < Long.MIN_VALUE + (1L << 41) && date > 0) {
                    String text = new String(Base64.decode(parts[2], Base64.URL_SAFE), StandardCharsets.UTF_8);
                    return new BygramNoticeReply(id, date, text);
                }
            } catch (IllegalArgumentException ignored) {
                // A malformed entity is just ordinary message content.
            }
        }
        return null;
    }
}
