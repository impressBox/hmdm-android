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

package com.hmdm.launcher.impressbox.command.diag;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public class CappedReaderTest {

    private static InputStream of(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void textUnderTheCapIsReturnedWhole() {
        assertEquals("hello\n", CappedReader.read(of("hello\n"), 100));
    }

    @Test
    public void textExactlyAtTheCapHasNoMarker() {
        assertEquals("xxxx", CappedReader.read(of("xxxx"), 4));
    }

    @Test
    public void longerTextIsCutAndSaysSo() {
        assertEquals("xxxx\n[cut at 4 bytes]\n", CappedReader.read(of("xxxxxxxxxx"), 4));
    }

    @Test
    public void aCapInsideACharacterDropsTheBrokenCharacter() {
        assertEquals("é\n[cut at 3 bytes]\n", CappedReader.read(of("ééé"), 3));
    }

    @Test
    public void aReadErrorEndsTheTextWithANote() {
        InputStream broken = new InputStream() {
            int n;

            @Override
            public int read() throws IOException {
                if (n++ < 3) {
                    return 'a';
                }
                throw new IOException("gone");
            }
        };
        String s = CappedReader.read(broken, 100);
        assertTrue(s, s.startsWith("aaa"));
        assertTrue(s, s.contains("[read failed: IOException]"));
    }
}
