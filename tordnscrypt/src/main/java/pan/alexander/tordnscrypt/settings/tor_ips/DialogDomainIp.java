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

import android.widget.EditText;
import androidx.appcompat.app.AlertDialog;
import androidx.annotation.NonNull;
import java.lang.ref.WeakReference;
import pan.alexander.tordnscrypt.R;

public abstract class DialogDomainIp extends AlertDialog.Builder {
    private final WeakReference<UnlockTorIpsFragment> fragmentReference;

    public DialogDomainIp(@NonNull WeakReference<UnlockTorIpsFragment> fragmentReference) {
        super(fragmentReference.get().requireContext());
        this.fragmentReference = fragmentReference;
    }

    AlertDialog createEditor(EditText input, DomainIpEntity oldEntry) {
        setPositiveButton(R.string.ok, null);
        setNegativeButton(R.string.cancel, (dialog, which) -> dialog.cancel());
        AlertDialog dialog = super.create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    UnlockTorIpsFragment fragment = fragmentReference.get();
                    if (fragment == null) {
                        dialog.dismiss();
                        return;
                    }
                    if (fragment.viewModel.submitEntry(input.getText().toString(), oldEntry,
                            fragment.isIncludeIPv6Addresses())) {
                        dialog.dismiss();
                    } else {
                        input.setError(fragment.getString(R.string.pref_fast_unlock_host_wrong));
                    }
                }));
        return dialog;
    }
}
