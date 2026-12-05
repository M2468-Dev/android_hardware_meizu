/* SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0 */
package org.meizu.awlight.settings;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.SearchView;
import android.widget.TextView;

import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.meizu.awlight.AwLightApplication;
import org.meizu.awlight.AwLightSettingsActivity;
import org.meizu.awlight.R;
import org.meizu.awlight.manager.AwLightController;

public final class RingAppsFragment extends SettingsBasePreferenceFragment {
    private static final String STATE_SEARCH_QUERY = "search_query";

    private final ExecutorService mLoader = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final Map<String, SwitchPreferenceCompat> mApps = new LinkedHashMap<>();
    private final AwLightController.Observer mObserver = this::render;
    private AwLightController mController;
    private boolean mMusic;
    private SwitchPreferenceCompat mSelectAll;
    private PreferenceCategory mAllowed;
    private PreferenceCategory mBlocked;
    private Preference mEmpty;
    private Set<String> mShownPackages;
    private boolean mDestroyed;
    private String mSearchQuery = "";

    @Override
    public void onCreatePreferences(Bundle state, String rootKey) {
        if (state != null) mSearchQuery = state.getString(STATE_SEARCH_QUERY, "");
        mMusic = "music_apps".equals(
                requireArguments().getString(AwLightSettingsActivity.EXTRA_FEATURE));
        mController = AwLightApplication.controller(requireContext());
        PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(requireContext());
        setPreferenceScreen(screen);
        mSelectAll = new SwitchPreferenceCompat(requireContext());
        mSelectAll.setKey("select_all");
        mSelectAll.setTitle(R.string.select_all);
        mSelectAll.setPersistent(false);
        mSelectAll.setIconSpaceReserved(false);
        mSelectAll.setEnabled(false);
        mSelectAll.setOnPreferenceChangeListener((row, value) -> {
            if (!(value instanceof Boolean) || mApps.isEmpty()
                    || !mController.getSnapshot().canEdit) return false;
            setPackagesAllowed(mApps.keySet(), (Boolean) value);
            return true;
        });
        screen.addPreference(mSelectAll);
        Preference loading = new Preference(requireContext());
        loading.setTitle(com.android.internal.R.string.loading);
        loading.setSelectable(false);
        screen.addPreference(loading);
        Context context = requireContext().getApplicationContext();
        mLoader.execute(() -> {
            List<AppEntry> entries = loadApplications(context, mMusic);
            mMain.post(() -> {
                if (mDestroyed || !isAdded()) return;
                showApplications(entries);
            });
        });
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle state) {
        View content = inflater.inflate(R.layout.supported_applications, container, false);
        ViewGroup listContainer = content.requireViewById(R.id.apps_list_container);
        listContainer.addView(super.onCreateView(inflater, listContainer, state));
        return content;
    }

    @Override
    public void onViewCreated(View view, Bundle state) {
        super.onViewCreated(view, state);
        SearchView search = view.findViewById(R.id.search_apps);
        TextView input = search.requireViewById(com.android.internal.R.id.search_src_text);
        input.setTextSize(16);
        search.setQuery(mSearchQuery, false);
        search.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                return false;
            }

            @Override
            public boolean onQueryTextChange(String query) {
                if (!mSearchQuery.equals(query)) {
                    mSearchQuery = query;
                    render(mController.getSnapshot());
                }
                return true;
            }
        });
    }

    @Override
    public void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString(STATE_SEARCH_QUERY, mSearchQuery);
    }

    private static List<AppEntry> loadApplications(Context context, boolean includeDisabled) {
        PackageManager packages = context.getPackageManager();
        List<AppEntry> entries = new ArrayList<>();
        try {
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            Set<String> launcherPackages = new HashSet<>();
            for (ResolveInfo activity : packages.queryIntentActivities(launcher, 0)) {
                if (activity.activityInfo.exported) {
                    launcherPackages.add(activity.activityInfo.packageName);
                }
            }
            for (ApplicationInfo info : packages.getInstalledApplications(0)) {
                if (Thread.currentThread().isInterrupted()) return entries;
                if ((!info.enabled && !includeDisabled) || info.isResourceOverlay()) continue;
                if ((info.flags & (ApplicationInfo.FLAG_SYSTEM
                        | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                        && !launcherPackages.contains(info.packageName)) continue;
                try {
                    entries.add(new AppEntry(info.packageName, info.loadLabel(packages).toString(),
                            info.loadIcon(packages)));
                } catch (RuntimeException ignored) {
                    // Packages can be removed while this list is loading.
                }
            }
            Collator collator = Collator.getInstance(context.getResources()
                    .getConfiguration().getLocales().get(0));
            entries.sort((first, second) -> {
                int order = collator.compare(first.label, second.label);
                return order != 0 ? order : first.packageName.compareTo(second.packageName);
            });
        } catch (RuntimeException ignored) {
            entries.clear();
        }
        return entries;
    }

    private void showApplications(List<AppEntry> entries) {
        PreferenceScreen screen = getPreferenceScreen();
        screen.removeAll();
        mApps.clear();
        mShownPackages = null;
        screen.addPreference(mSelectAll);
        mAllowed = new PreferenceCategory(requireContext());
        mAllowed.setTitle(R.string.enabled);
        mBlocked = new PreferenceCategory(requireContext());
        mBlocked.setTitle(R.string.disabled);
        screen.addPreference(mAllowed);
        screen.addPreference(mBlocked);
        for (AppEntry entry : entries) {
            SwitchPreferenceCompat preference = new SwitchPreferenceCompat(requireContext());
            preference.setKey(entry.packageName);
            preference.setTitle(entry.label);
            preference.setIcon(entry.icon);
            preference.setPersistent(false);
            preference.setOrder(mApps.size());
            preference.setOnPreferenceChangeListener((row, value) -> {
                if (!(value instanceof Boolean)) return false;
                setPackagesAllowed(Set.of(entry.packageName), (Boolean) value);
                return true;
            });
            mApps.put(entry.packageName, preference);
        }
        mEmpty = new Preference(requireContext());
        mEmpty.setTitle(entries.isEmpty()
                ? R.string.no_applications : R.string.no_matching_applications);
        mEmpty.setSelectable(false);
        screen.addPreference(mEmpty);
        render(mController.getSnapshot());
    }

    private void setPackagesAllowed(Set<String> packages, boolean allowed) {
        if (mMusic) mController.setMusicPackagesAllowed(packages, allowed);
        else mController.setNotificationPackagesAllowed(packages, allowed);
    }

    @Override
    public void onResume() {
        super.onResume();
        requireActivity().setTitle(R.string.supported_applications);
        mController.addObserver(mObserver);
    }

    @Override
    public void onPause() {
        mController.removeObserver(mObserver);
        super.onPause();
    }

    @Override
    public void onDestroy() {
        mDestroyed = true;
        mLoader.shutdownNow();
        super.onDestroy();
    }

    private void render(AwLightController.Snapshot state) {
        if (mDestroyed || !isAdded()) return;
        String query = mSearchQuery.trim().toLowerCase(Locale.ROOT);
        mSelectAll.setVisible(query.isEmpty());
        if (mAllowed == null) return;
        Set<String> packages = mMusic ? state.preferences.musicAllowedPackages
                : state.preferences.notificationBlockedPackages;
        RecyclerView list = mShownPackages != null && !packages.equals(mShownPackages)
                && getView() != null ? getListView() : null;
        RecyclerView.LayoutManager layout = list == null ? null : list.getLayoutManager();
        Parcelable position = layout == null ? null : layout.onSaveInstanceState();
        boolean allAllowed = !mApps.isEmpty();
        boolean showAllowed = false;
        boolean showBlocked = false;
        for (Map.Entry<String, SwitchPreferenceCompat> app : mApps.entrySet()) {
            boolean allowed = mMusic ? packages.contains(app.getKey())
                    : state.preferences.isNotificationPackageAllowed(app.getKey());
            PreferenceCategory target = allowed ? mAllowed : mBlocked;
            SwitchPreferenceCompat row = app.getValue();
            if (row.getParent() != target) {
                if (row.getParent() != null) row.getParent().removePreference(row);
                target.addPreference(row);
            }
            row.setChecked(allowed);
            row.setEnabled(state.canEdit);
            boolean matches = query.isEmpty()
                    || row.getTitle().toString().toLowerCase(Locale.ROOT).contains(query)
                    || app.getKey().toLowerCase(Locale.ROOT).contains(query);
            row.setVisible(matches);
            showAllowed |= matches && allowed;
            showBlocked |= matches && !allowed;
            allAllowed &= allowed;
        }
        mAllowed.setVisible(showAllowed);
        mBlocked.setVisible(showBlocked);
        mEmpty.setVisible(!showAllowed && !showBlocked);
        mShownPackages = packages;
        if (position != null) list.post(() -> {
            if (getView() != null && getListView() == list
                    && list.getLayoutManager() == layout) layout.onRestoreInstanceState(position);
        });
        mSelectAll.setChecked(allAllowed);
        mSelectAll.setEnabled(state.canEdit && !mApps.isEmpty());
    }

    private static final class AppEntry {
        final String packageName;
        final String label;
        final Drawable icon;

        AppEntry(String packageName, String label, Drawable icon) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
        }
    }
}
