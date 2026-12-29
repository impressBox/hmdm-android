/*
 * Copyright (C) 2026 impressBox
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hmdm.launcher.impressbox.adb.fence;

/** Picks the executor for the setting. {@code none} has no way to get root: every run is a hard failure. */
public final class RootRoutes {

    private RootRoutes() {
    }

    public static RootExecutor forRoute(RootRoute route, ShellRunner runner) {
        switch (route) {
            case SU:
                return new SuRootExecutor(runner);
            case ADBD_ROOT:
                return new AdbdRootExecutor();
            default:
                return new RootExecutor() {
                    @Override
                    public String route() {
                        return RootRoute.NONE.wire;
                    }

                    @Override
                    public RootOutcome run(String script, long timeoutMs) {
                        return RootOutcome.hard("no_root_route");
                    }
                };
        }
    }
}
