package org.telegram.messenger;

import org.telegram.messenger.secretmedia.EncryptedFileInputStream;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Local files for messages already captured by the Spy archive. */
public final class BygramSpyMedia {
    private static final DispatchQueue2 queue = new DispatchQueue2("bygramSpyMedia");

    private BygramSpyMedia() {}

    private static File directory(long owner, long dialogId, int messageId) {
        File root = new File(ApplicationLoader.applicationContext.getNoBackupFilesDir(), "bygram_spy_media");
        File account = new File(root, Long.toString(owner));
        if (dialogId == 0) return account;
        File dialog = new File(account, Long.toString(dialogId));
        return messageId == 0 ? dialog : new File(dialog, Integer.toString(messageId));
    }

    private static boolean validName(String name) {
        return name != null && !name.isEmpty() && !name.startsWith(".") && name.indexOf('/') < 0 && name.indexOf('\\') < 0;
    }

    public static boolean isDisappearing(TLRPC.Message message) {
        TLRPC.MessageMedia media = MessageObject.getMedia(message);
        return message.ttl > 0 || message.ttl_period > 0 || media != null && media.ttl_seconds > 0;
    }

    static File find(int account, TLRPC.Message message, String name) {
        if (message == null || !message.bygramDeleted || message.id == 0 || !validName(name)) return null;
        long owner = UserConfig.getInstance(account).getClientUserId();
        long dialogId = MessageObject.getDialogId(message);
        if (owner == 0 || dialogId == 0) return null;
        File file = new File(directory(owner, dialogId, message.id), name);
        return file.isFile() && file.length() > 0 ? file : null;
    }

    static File findPhoto(int account, TLRPC.Message message, TLRPC.Photo photo) {
        if (photo == null) return null;
        File best = null;
        long bestArea = 0;
        for (TLRPC.PhotoSize size : photo.sizes) {
            long area = (long) size.w * size.h;
            if (area <= bestArea) continue;
            File candidate = find(account, message, FileLoader.getAttachFileName(size));
            if (candidate != null) {
                best = candidate;
                bestArea = area;
            }
        }
        return best;
    }

    private static ArrayList<TLObject> attachments(TLRPC.MessageMedia media) {
        ArrayList<TLObject> attachments = new ArrayList<>();
        if (media == null) return attachments;
        addPhoto(attachments, media.photo);
        addDocument(attachments, media.document);
        if (media.webpage != null) {
            addPhoto(attachments, media.webpage.photo);
            addDocument(attachments, media.webpage.document);
        }
        if (media.alt_documents != null) {
            for (TLRPC.Document document : media.alt_documents) addDocument(attachments, document);
        }
        if (media.extended_media != null) {
            for (TLRPC.MessageExtendedMedia extended : media.extended_media) {
                if (extended instanceof TLRPC.TL_messageExtendedMedia available) {
                    addPhoto(attachments, available.media.photo);
                    addDocument(attachments, available.media.document);
                }
            }
        }
        return attachments;
    }

    private static void addPhoto(List<TLObject> attachments, TLRPC.Photo photo) {
        if (photo != null) {
            for (TLRPC.PhotoSize size : photo.sizes) {
                if (size.location != null && !(size instanceof TLRPC.TL_photoStrippedSize)) attachments.add(size);
            }
        }
    }

    private static void addDocument(List<TLObject> attachments, TLRPC.Document document) {
        if (document != null && !(document instanceof TLRPC.TL_documentEmpty)) {
            attachments.add(document);
            for (TLRPC.PhotoSize thumb : document.thumbs) {
                if (thumb.location != null && !(thumb instanceof TLRPC.TL_photoStrippedSize)) attachments.add(thumb);
            }
        }
    }

    static void preserve(FileLoader loader, int account, long dialogId, int messageId, TLRPC.Message message) {
        if (message == null || messageId == 0 || !BygramSpyMode.isHistoryAllowed(account, dialogId)) return;
        long owner = UserConfig.getInstance(account).getClientUserId();
        if (owner == 0) return;
        TLRPC.MessageMedia media = MessageObject.getMedia(message);
        ArrayList<TLObject> attachments = attachments(media);
        if (attachments.isEmpty()) return;
        message.id = messageId;
        message.dialog_id = dialogId;
        message.bygramDeleted = true;
        String primary = FileLoader.getMessageFileName(message);
        TLRPC.Photo photo = media.photo != null ? media.photo : media.webpage == null ? null : media.webpage.photo;
        boolean canFetch = !isDisappearing(message) && !DialogObject.isEncryptedDialog(dialogId);
        queue.postRunnable(() -> {
            if (owner != UserConfig.getInstance(account).getClientUserId()
                    || !BygramSpyMode.isHistoryAllowed(account, dialogId)) return;
            File directory = directory(owner, dialogId, messageId);
            for (TLObject attachment : attachments) {
                String name = FileLoader.getAttachFileName(attachment);
                if (!validName(name)) continue;
                File main = attachment == MessageObject.getDocument(message) && message.attachPath != null
                        ? new File(message.attachPath) : null;
                if (copy(directory, name, main)) continue;
                File cache = loader.getPathToAttach(attachment, null, true, true);
                if (copy(directory, name, cache)) continue;
                if (copy(directory, name, loader.getPathToAttach(attachment, null, false, true))) continue;
                if (canFetch && name.equals(primary)) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (owner != UserConfig.getInstance(account).getClientUserId()
                                || !BygramSpyMode.isHistoryAllowed(account, dialogId)) return;
                        if (attachment instanceof TLRPC.Document document) {
                            loader.loadFile(document, message, FileLoader.PRIORITY_LOW, 1);
                        } else if (attachment instanceof TLRPC.PhotoSize size) {
                            ImageLocation location = ImageLocation.getForPhoto(size, photo);
                            if (location != null) loader.loadFile(location, message, "jpg", FileLoader.PRIORITY_LOW, 1);
                        }
                    });
                }
            }
        });
    }

    static void didLoad(int account, Object parent, String name, File file) {
        TLRPC.Message message = parent instanceof MessageObject object ? object.messageOwner
                : parent instanceof TLRPC.Message raw ? raw : null;
        if (message == null || !validName(name)
                || !message.bygramDeleted && !BygramSpyMode.getBoolean(account, BygramSpyMode.SPY_SAVE_DELETED)) return;
        long dialogId = MessageObject.getDialogId(message);
        long owner = UserConfig.getInstance(account).getClientUserId();
        if (dialogId == 0 || owner == 0 || message.id == 0 || !BygramSpyMode.isHistoryAllowed(account, dialogId)) return;
        MessagesStorage storage = MessagesStorage.getInstance(account);
        storage.getStorageQueue().postRunnable(() -> {
            if (!storage.hasSavedBygramMessage(dialogId, message.id)) return;
            queue.postRunnable(() -> {
                if (owner == UserConfig.getInstance(account).getClientUserId()) {
                    copy(directory(owner, dialogId, message.id), name, file);
                }
            });
        });
    }

    private static boolean copy(File directory, String name, File source) {
        File target = new File(directory, name);
        if (target.isFile() && target.length() > 0) return true;
        if (source == null) return false;

        boolean encrypted = source.getName().endsWith(".enc");
        if (!source.isFile() && !encrypted) {
            source = new File(source.getAbsolutePath() + ".enc");
            encrypted = true;
        }
        if (!source.isFile() || source.length() <= 0 || !directory.isDirectory() && !directory.mkdirs()) return false;
        File key = encrypted ? new File(FileLoader.getInternalCacheDir(), source.getName() + ".key") : null;
        if (key != null && (!key.isFile() || key.length() < 48)) return false;

        File temporary = new File(directory, "." + name + ".part");
        try (InputStream input = encrypted ? new EncryptedFileInputStream(source, key) : new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(temporary)) {
            byte[] buffer = new byte[64 * 1024];
            long remaining = source.length();
            while (remaining > 0) {
                int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read <= 0) return false;
                output.write(buffer, 0, read);
                remaining -= read;
            }
            return temporary.renameTo(target);
        } catch (Exception error) {
            FileLog.e(error);
            return false;
        } finally {
            temporary.delete();
        }
    }

    static void remove(long owner, long dialogId, int messageId) {
        if (owner != 0) {
            queue.postRunnable(() -> delete(directory(owner, dialogId, messageId)));
        }
    }

    static void measure(long owner, Utilities.Callback<Long> result) {
        queue.postRunnable(() -> {
            long bytes = size(directory(owner, 0, 0));
            AndroidUtilities.runOnUIThread(() -> result.run(bytes));
        });
    }

    private static long size(File entry) {
        if (entry.isFile()) return entry.length();
        File[] children = entry.listFiles();
        long bytes = 0;
        if (children != null) for (File child : children) bytes += size(child);
        return bytes;
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }
}

