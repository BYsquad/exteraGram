package org.telegram.ui;

import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;

import com.exteragram.messenger.preferences.BasePreferencesActivity;

import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;

public final class BygramPeerPickerActivity extends BasePreferencesActivity {
    private static final class PickerCellFactory extends UItem.UItemFactory<DialogCell> {
        @Override public DialogCell createView(Context context, RecyclerListView listView, int account,
                                               int classGuid, Theme.ResourcesProvider resourcesProvider) {
            return new DialogCell(null, context, false, false, account, resourcesProvider) {
                @Override public boolean onTouchEvent(MotionEvent event) {
                    return false;
                }

                @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(info);
                    info.setClassName("android.widget.CheckBox");
                    info.setCheckable(true);
                    info.setChecked(checkBox != null && checkBox.isChecked());
                    info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
                }
            };
        }

        @Override public void bindView(View view, UItem item, boolean divider, UniversalAdapter adapter,
                                       UniversalRecyclerView listView) {
            DialogCell cell = (DialogCell) view;
            cell.useSeparator = divider;
            String fallbackName = item.object instanceof TLRPC.User user && user.id == 0 ? user.first_name : null;
            cell.setTitleOverride(fallbackName);
            cell.setDialog(item.dialogId, null, 0, false, false);
            if (fallbackName != null) {
                AvatarDrawable avatar = new AvatarDrawable();
                avatar.setInfo(item.dialogId, fallbackName, null);
                cell.avatarImage.setImageBitmap(avatar);
            }
            cell.setDialogSelected(item.checked);
            cell.setChecked(item.checked, false);
        }

        @Override public boolean contentsEquals(UItem oldItem, UItem newItem) {
            return super.contentsEquals(oldItem, newItem) && oldItem.checked == newItem.checked;
        }
    }

    static { UItem.UItemFactory.setup(new PickerCellFactory()); }

    private final String customTitle;
    private final boolean multiple;
    private final Utilities.Callback<ArrayList<Long>> onSelected;
    private final ArrayList<Long> ids = new ArrayList<>();
    private final java.util.HashSet<Long> added = new java.util.HashSet<>();
    private final ArrayList<TLObject> peers = new ArrayList<>();
    private final LinkedHashSet<Long> selected = new LinkedHashSet<>();
    private Runnable confirmed;
    private boolean allowEmpty;
    private String query = "";

    public BygramPeerPickerActivity(boolean multiple, Utilities.Callback<ArrayList<Long>> onSelected) {
        this(null, multiple, onSelected);
    }

    public BygramPeerPickerActivity(String customTitle, boolean multiple, Utilities.Callback<ArrayList<Long>> onSelected) {
        this.customTitle = customTitle;
        this.multiple = multiple;
        this.onSelected = onSelected;
    }

    public void add(long id, TLObject peer) {
        if (peer == null || !added.add(id)) return;
        ids.add(id);
        peers.add(peer);
    }

    public void setSelection(java.util.Collection<Long> ids) {
        selected.clear();
        selected.addAll(ids);
        allowEmpty = true;
    }

    @Override public String getTitle() {
        return customTitle == null ? getString(R.string.BygramSelectChats) : customTitle;
    }

    @Override protected void populateActionBarMenu(ActionBarMenu menu) {
        ActionBarMenuItem search = menu.addItem(2, R.drawable.msg_search).setIsSearchField(true);
        ActionBarMenuItem done = menu.addItem(1, R.drawable.ic_ab_done);
        done.setContentDescription(getString(R.string.Done));
        search
                .setActionBarMenuItemSearchListener(new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
                    @Override public void onSearchExpand() {
                        done.setVisibility(View.GONE);
                    }

                    @Override public void onSearchCollapse() {
                        done.setVisibility(View.VISIBLE);
                        query = "";
                        refreshPreferenceItems();
                    }

                    @Override public void onTextChanged(EditText editText) {
                        query = editText.getText().toString().trim().toLowerCase(Locale.ROOT);
                        refreshPreferenceItems();
                    }
                });
        search.setSearchFieldHint(getString(R.string.Search));
        search.setContentDescription(getString(R.string.Search));
    }

    @Override protected void onActionBarItemClick(int id) {
        if (id != 1 || !allowEmpty && selected.isEmpty() || confirmed != null) return;
        ArrayList<Long> result = new ArrayList<>(selected);
        confirmed = () -> onSelected.run(result);
        finishFragment();
    }

    @Override public void onTransitionAnimationEnd(boolean isOpen, boolean backward) {
        super.onTransitionAnimationEnd(isOpen, backward);
        if (!isOpen && confirmed != null) {
            Runnable callback = confirmed;
            confirmed = null;
            org.telegram.messenger.AndroidUtilities.runOnUIThread(callback);
        }
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        for (int i = 0; i < peers.size(); i++) {
            TLObject peer = peers.get(i);
            if (!matchesSearch(peer)) continue;
            long dialogId = ids.get(i);
            UItem item = UItem.ofFactory(PickerCellFactory.class).setId(i + 1);
            item.dialogId = dialogId;
            item.object = peer;
            items.add(item.setChecked(selected.contains(dialogId)));
        }
    }

    private boolean matchesSearch(TLObject peer) {
        if (query.isEmpty()) return true;
        String name;
        String username;
        if (peer instanceof TLRPC.User user) {
            name = UserObject.getUserName(user);
            username = UserObject.getPublicUsername(user);
        } else if (peer instanceof TLRPC.Chat chat) {
            name = chat.title;
            username = ChatObject.getPublicUsername(chat);
        } else {
            return false;
        }
        return (name != null && name.toLowerCase(Locale.ROOT).contains(query))
                || (username != null && ("@" + username).toLowerCase(Locale.ROOT).contains(query));
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id < 1 || item.id > ids.size()) return;
        long id = ids.get(item.id - 1);
        if (!selected.remove(id)) {
            if (!multiple) selected.clear();
            selected.add(id);
        }
        refreshPreferenceItems();
    }
}
