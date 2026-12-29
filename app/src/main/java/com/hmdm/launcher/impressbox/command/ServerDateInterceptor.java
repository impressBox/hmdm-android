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

package com.hmdm.launcher.impressbox.command;

import java.io.IOException;

import okhttp3.Interceptor;
import okhttp3.Response;

/**
 * Feeds the Date header of every HMDM answer (sync, long poll, ...) to {@link CommandRuntime#CLOCK}, the server time
 * of the command verifier. It changes nothing in the request or the answer.
 */
public final class ServerDateInterceptor implements Interceptor {

    @Override
    public Response intercept(Chain chain) throws IOException {
        Response response = chain.proceed(chain.request());
        CommandRuntime.CLOCK.observeDateHeader(response.header("Date"));
        return response;
    }
}
