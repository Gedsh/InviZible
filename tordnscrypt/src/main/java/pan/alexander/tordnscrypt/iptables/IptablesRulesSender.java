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

package pan.alexander.tordnscrypt.iptables;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import androidx.core.os.BundleCompat;

import java.util.List;

import pan.alexander.tordnscrypt.settings.PathVars;
import pan.alexander.tordnscrypt.utils.root.RootCommands;

import static pan.alexander.tordnscrypt.utils.root.RootCommandsMark.IPTABLES_MARK;

abstract class IptablesRulesSender implements IptablesRules {

    Context context;
    PathVars pathVars;
    String appDataDir;
    String rejectAddress;

    boolean runModulesWithRoot;
    Tethering tethering;
    private final IptablesCommandResultHandler resultHandler;
    boolean routeAllThroughTor;
    boolean blockHttp;
    boolean preventDnsLeaks;
    boolean apIsOn;
    boolean modemIsOn;
    boolean lan;

    IptablesRulesSender(Context context, PathVars pathVars) {
        this.context = context;

        this.pathVars = pathVars;
        appDataDir = pathVars.getAppDataDir();
        rejectAddress = pathVars.getRejectAddress();

        tethering = new Tethering(context);

        resultHandler = new IptablesCommandResultHandler();
    }

    @Override
    public void close() {
        resultHandler.close();
    }


    @Override
    public boolean isLastIptablesCommandsReturnError() {
        return resultHandler.getLastIptablesCommandsReturnError();
    }

    @Override
    public void sendToRootExecService(List<String> commands) {
        sendToRootExecService(commands, false);
    }

    @Override
    public void sendToRootExecService(List<String> commands, boolean replacesRules) {
        long request = resultHandler.beginRequest(replacesRules);
        if (request < 0) {
            return;
        }
        ResultReceiver completion = new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override
            protected void onReceiveResult(int resultCode, Bundle resultData) {
                if (resultData != null) {
                    resultData.setClassLoader(RootCommands.class.getClassLoader());
                }
                RootCommands result = resultData == null ? null
                        : BundleCompat.getSerializable(resultData, "CommandsResult", RootCommands.class);
                resultHandler.completeRequest(request, context, result);
            }
        };
        if (!RootCommands.execute(context, commands, IPTABLES_MARK, completion)) {
            completion.send(1, null);
        }
    }

    @Override
    public boolean hasPendingRootWork() {
        return resultHandler.hasPendingWork();
    }
}
