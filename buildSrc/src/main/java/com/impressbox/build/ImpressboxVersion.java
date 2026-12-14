package com.impressbox.build;

import java.util.Locale;

/**
 * Version scheme of the impressbox launcher build. Pure Java, no Gradle or Android types: app/build.gradle
 * calls it (through buildSrc) and the JVM unit test in app/src/test compiles this same file, so there is
 * one source of truth.
 *
 * Rules:
 *  - versionCode: Android refuses a downgrade of a device-owner launcher, so every build must be strictly
 *    higher than the shipped 6.39 (16390), the earlier CI builds (16391) and every earlier CI build.
 *    CI build:  CI_BASE + GITHUB_RUN_NUMBER. The run number only grows, so the code always grows, whatever
 *               the branch or tag. CI_BASE (1,000,000) is far above all earlier codes (16240, 16390, 16391).
 *    Local build (no CI run number): LOCAL_CODE (16392). It installs over the shipped 6.39 but is below
 *               every CI build, so a local test build never blocks a later CI build, and its name says -local.
 *  - versionName: Headwind ranks versions by the digits of each dot part ("6.39.1-zilvaras.9" = 6.39.1.9),
 *    letters are ignored and a suffix adds parts.
 *    Tag build:    line.N                (tag "6.39.2" or "v6.39.2")
 *    Branch build: line.R-name.run       (R = last released N, name without digits, run = run number)
 *    so a branch build ranks above release R and below the next release R+1; a tag always outranks the
 *    branch builds made before it. Names have no digits, otherwise they would change the ranking.
 *    Local build:  line.R-local.0
 *  - Lab build (COMMAND_BUILD_KIND=lab, review-1a L5): "-lab" goes into the name, after the label and before the
 *    run number: line.R-name-lab.run, line.R-local-lab.0. "lab" has no digits, so the ranking is exactly that of the
 *    same build without it. A tag build can never be a lab build: compute() refuses it (a lab APK must not carry
 *    a release name, or it could be uploaded to the production application).
 */
public final class ImpressboxVersion {
    public static final int CI_BASE = 1_000_000;
    public static final int LOCAL_CODE = 16_392;
    /** Android's upper limit for versionCode. */
    public static final int MAX_CODE = 2_100_000_000;
    private static final int MAX_NAME = 20;

    public static final class Result {
        public final int code;
        public final String name;

        Result(int code, String name) {
            this.code = code;
            this.name = name;
        }

        @Override
        public String toString() {
            return name + " (" + code + ")";
        }
    }

    private ImpressboxVersion() {
    }

    /**
     * @param line        "6.39"
     * @param lastRelease N of the newest released tag (line.N)
     * @param runNumber   GITHUB_RUN_NUMBER, or null / empty outside CI
     * @param refType     GITHUB_REF_TYPE ("tag" or "branch"), may be null
     * @param refName     GITHUB_REF_NAME, may be null
     */
    public static Result compute(String line, int lastRelease, String runNumber, String refType, String refName) {
        return compute(line, lastRelease, runNumber, refType, refName, false);
    }

    /** As above; {@code lab} puts "-lab" in the name (digits unchanged) and is refused for a tag build. */
    public static Result compute(String line, int lastRelease, String runNumber, String refType, String refName,
                                 boolean lab) {
        String mark = lab ? "-lab" : "";
        if (line == null || !line.matches("\\d+\\.\\d+")) {
            throw new IllegalArgumentException("line must be major.minor, got: " + line);
        }
        if (lastRelease < 0) {
            throw new IllegalArgumentException("lastRelease must be >= 0");
        }
        if (runNumber == null || runNumber.trim().isEmpty()) {
            return new Result(LOCAL_CODE, line + "." + lastRelease + "-local" + mark + ".0");
        }
        long run;
        try {
            run = Long.parseLong(runNumber.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad run number: " + runNumber);
        }
        if (run < 1 || CI_BASE + run >= MAX_CODE) {
            throw new IllegalArgumentException("run number out of range: " + run);
        }
        int code = (int) (CI_BASE + run);
        if ("tag".equals(refType)) {
            if (lab) {
                throw new IllegalArgumentException("a tag build must be a release build, but COMMAND_BUILD_KIND is lab"
                        + " (remove -PcommandBuildKind=lab; lab APKs are built from branches only)");
            }
            String t = refName == null ? "" : refName;
            if (t.startsWith("v")) {
                t = t.substring(1);
            }
            String prefix = line + ".";
            if (!t.startsWith(prefix) || !t.substring(prefix.length()).matches("\\d{1,4}")) {
                throw new IllegalArgumentException("tag must be " + line + ".N, got: " + refName);
            }
            return new Result(code, t);
        }
        return new Result(code, line + "." + lastRelease + "-" + branchLabel(refName) + mark + "." + run);
    }

    /** Letters only, lower case, at most 20 characters; "build" if nothing is left. */
    static String branchLabel(String refName) {
        String s = refName == null ? "" : refName;
        // "zilvaras/hmdm-P0.3" -> use the whole name, slashes become dashes
        s = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z]+", "-").replaceAll("^-+|-+$", "");
        if (s.length() > MAX_NAME) {
            s = s.substring(0, MAX_NAME).replaceAll("-+$", "");
        }
        return s.isEmpty() ? "build" : s;
    }
}
