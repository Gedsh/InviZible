/*
    This file is part of InviZible Pro.

    InviZible Pro is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    InviZible Pro is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with InviZible Pro.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2019-2025 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.main_fragment;

import android.content.SharedPreferences;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentPagerAdapter;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

import pan.alexander.tordnscrypt.connection_logs.ConnectionLogsFragment;
import pan.alexander.tordnscrypt.dnscrypt_fragment.DNSCryptRunFragment;
import pan.alexander.tordnscrypt.itpd_fragment.ITPDRunFragment;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.tor_fragment.TorRunFragment;

import static pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPED;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS;

public class ViewPagerAdapter extends FragmentPagerAdapter {
    public static final int MAIN_SCREEN_FRAGMENT_QUANTITY = 5;
    private final SharedPreferences preferences;
    private final ModulesStatus modulesStatus = ModulesStatus.getInstance();
    private final EnumMap<PagerTitle, Fragment> fragments = new EnumMap<>(PagerTitle.class);
    private final List<PagerTitle> pages = new ArrayList<>(MAIN_SCREEN_FRAGMENT_QUANTITY);

    public ViewPagerAdapter(@NonNull FragmentManager manager, int behavior,
                           SharedPreferences preferences) {
        super(manager, behavior);
        this.preferences = preferences;
        updatePages();
    }

    @NonNull
    @Override
    public Fragment getItem(int position) {
        PagerTitle title = pages.get(position);
        Fragment fragment = fragments.get(title);
        if (fragment == null) {
            fragment = switch (title) {
                case MAIN -> new MainFragment();
                case LOG -> new ConnectionLogsFragment();
                case DNS -> new DNSCryptRunFragment();
                case TOR -> new TorRunFragment();
                case I2P -> new ITPDRunFragment();
            };
            fragments.put(title, fragment);
        }
        return fragment;
    }

    @Override
    public int getCount() {
        return pages.size();
    }

    @NonNull
    @Override
    public Object instantiateItem(@NonNull ViewGroup container, int position) {
        Fragment fragment = (Fragment) super.instantiateItem(container, position);
        fragments.put(pages.get(position), fragment);
        return fragment;
    }

    @Override
    public int getItemPosition(@NonNull Object object) {
        for (int position = 0; position < pages.size(); position++) {
            if (fragments.get(pages.get(position)) == object) {
                return position;
            }
        }
        return POSITION_NONE;
    }

    @Override
    public long getItemId(int position) {
        // Stable across sorting; separate from legacy position IDs.
        return 100 + pages.get(position).ordinal();
    }

    @Override
    public CharSequence getPageTitle(int position) {
        return getPage(position).name();
    }

    public PagerTitle getPage(int position) {
        return pages.get(position);
    }

    public int getPagePosition(PagerTitle title) {
        int position = pages.indexOf(title);
        return Math.max(position, 0);
    }

    @Override
    public void notifyDataSetChanged() {
        updatePages();
        super.notifyDataSetChanged();
    }

    private void updatePages() {
        pages.clear();
        pages.add(PagerTitle.MAIN);
        PagerTitle[] modules = {PagerTitle.TOR, PagerTitle.DNS, PagerTitle.I2P};
        boolean[] running = {
                modulesStatus.getTorState() != STOPPED,
                modulesStatus.getDnsCryptState() != STOPPED,
                modulesStatus.getItpdState() != STOPPED
        };
        for (int i = 0; i < modules.length; i++) {
            if (running[i]) {
                pages.add(modules[i]);
            }
        }
        for (int i = 0; i < modules.length; i++) {
            if (!running[i]) {
                pages.add(modules[i]);
            }
        }
        boolean loggingActive = preferences.getBoolean(CONNECTION_LOGS, true)
                && modulesStatus.isConnectionLogActive();
        pages.add(loggingActive ? 1 : pages.size(), PagerTitle.LOG);
    }

    public enum PagerTitle {
        MAIN, DNS, TOR, I2P, LOG
    }
}
