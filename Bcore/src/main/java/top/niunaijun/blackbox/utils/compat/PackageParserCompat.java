package top.niunaijun.blackbox.utils.compat;

import android.content.pm.PackageParser;
import android.content.pm.PackageParser.Package;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;

import java.io.File;

import black.android.content.pm.BRPackageParser;
import black.android.content.pm.BRPackageParserLollipop;
import black.android.content.pm.BRPackageParserLollipop22;
import black.android.content.pm.BRPackageParserMarshmallow;
import black.android.content.pm.BRPackageParserNougat;
import black.android.content.pm.BRPackageParserPie;

import static android.os.Build.VERSION_CODES.LOLLIPOP;
import static android.os.Build.VERSION_CODES.LOLLIPOP_MR1;
import static android.os.Build.VERSION_CODES.M;
import static android.os.Build.VERSION_CODES.N;

public class PackageParserCompat {

    private static final String TAG = "PackageParserCompat";
    public static final int[] GIDS = new int[]{};
    private static final int API_LEVEL = Build.VERSION.SDK_INT;
    private static final int myUserId = 0;

    public static PackageParser createParser(File packageFile) {
        if (API_LEVEL >= M) {
            return BRPackageParserMarshmallow.get()._new();
        } else if (API_LEVEL >= LOLLIPOP_MR1) {
            return BRPackageParserLollipop22.get()._new();
        } else if (API_LEVEL >= LOLLIPOP) {
            return BRPackageParserLollipop.get()._new();
        }
        return null;
    }

    public static Package parsePackage(PackageParser parser, File packageFile, int flags) throws Throwable {
        if (shouldParseSplitDirectory(packageFile)) {
            File parentDir = packageFile.getParentFile();
            try {
                Package splitPkg = parsePackageInternal(parser, parentDir, flags);
                if (splitPkg != null) {
                    return splitPkg;
                }
            } catch (Throwable t) {
                Log.w(TAG, "Split directory parse failed for " + parentDir.getName() + ", falling back to base.apk", t);
            }
        }
        return parsePackageInternal(parser, packageFile, flags);
    }

    private static Package parsePackageInternal(PackageParser parser, File packageFile, int flags) throws Throwable {
        if (API_LEVEL >= M) {
            return BRPackageParserMarshmallow.getWithException(parser).parsePackage(packageFile, flags);
        } else if (API_LEVEL >= LOLLIPOP_MR1) {
            return BRPackageParserLollipop22.getWithException(parser).parsePackage(packageFile, flags);
        } else if (API_LEVEL >= LOLLIPOP) {
            return BRPackageParserLollipop.getWithException(parser).parsePackage(packageFile, flags);
        } else {
            return BRPackageParser.getWithException(parser).parsePackage(packageFile, null,
                    new DisplayMetrics(), flags);
        }
    }

    private static boolean shouldParseSplitDirectory(File inputFile) {
        if (inputFile == null || inputFile.isDirectory() || !"base.apk".equals(inputFile.getName())) {
            return false;
        }
        File parentDir = inputFile.getParentFile();
        if (parentDir == null || !parentDir.isDirectory() || !parentDir.canRead()) {
            return false;
        }
        String parentName = parentDir.getName();
        // Skip GMS splits to avoid memory/ANR overhead.
        if (parentName.startsWith("com.google.android.gms-")) {
            return false;
        }
        return hasSiblingSplits(parentDir);
    }

    private static boolean hasSiblingSplits(File parentDir) {
        File[] children = parentDir.listFiles();
        if (children == null) {
            return false;
        }
        for (File child : children) {
            if (child.isFile()) {
                String name = child.getName();
                if (name.endsWith(".apk")
                        && !"base.apk".equals(name)
                        && (name.startsWith("split_") || name.startsWith("config."))) {
                    return true;
                }
            }
        }
        return false;
    }

    public static void collectCertificates(PackageParser parser, Package p, int flags) throws Throwable {
        if (BuildCompat.isPie()) {
            BRPackageParserPie.getWithException().collectCertificates(p, true);
        } else if (API_LEVEL >= N) {
            BRPackageParserNougat.getWithException().collectCertificates(p, flags);
        } else if (API_LEVEL >= M) {
            BRPackageParserMarshmallow.getWithException(parser).collectCertificates(p, flags);
        } else if (API_LEVEL >= LOLLIPOP_MR1) {
            BRPackageParserLollipop22.getWithException(parser).collectCertificates(p, flags);
        } else if (API_LEVEL >= LOLLIPOP) {
            BRPackageParserLollipop.getWithException(parser).collectCertificates(p, flags);
        } else {
            BRPackageParser.get(parser).collectCertificates(p, flags);
        }
    }
}
