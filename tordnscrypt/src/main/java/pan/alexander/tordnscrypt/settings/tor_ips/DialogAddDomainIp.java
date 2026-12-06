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

    Copyright 2019-2026 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.settings.tor_ips;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import java.lang.ref.WeakReference;
import pan.alexander.tordnscrypt.R;

public class DialogAddDomainIp extends DialogDomainIp {
    private final WeakReference<UnlockTorIpsFragment> fragmentReference;

    public DialogAddDomainIp(@NonNull WeakReference<UnlockTorIpsFragment> fragmentReference) {
        super(fragmentReference);
        this.fragmentReference = fragmentReference;
    }

    @NonNull
    @Override
    public AlertDialog create() {
        UnlockTorIpsFragment fragment = fragmentReference.get();
        if (fragment == null) return super.create();
        boolean bypass = UnlockTorIpsFragment.DEVICE_VALUE.equals(fragment.viewModel.getDeviceOrTether())
                ? fragment.viewModel.getRouteAllThroughTorDevice()
                : fragment.viewModel.getRouteAllThroughTorTether();
        setTitle(bypass ? R.string.pref_tor_clearnet : R.string.pref_tor_unlock);
        View inputView = LayoutInflater.from(fragment.requireContext()).inflate(
                R.layout.edit_text_for_dialog, (ViewGroup) fragment.getView(), false);
        EditText input = inputView.findViewById(R.id.etForDialog);
        setView(inputView);
        return createEditor(input, null);
    }
}
