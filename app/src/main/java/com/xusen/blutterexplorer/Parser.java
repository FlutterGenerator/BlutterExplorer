package com.xusen.blutterexplorer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class Parser {
    private static final int MAX_BODY = 400000;
    private static final Pattern LIB = Pattern.compile("^// lib: .*?url: (\\S+)");
    private static final Pattern CLS = Pattern.compile("^(?:[a-z]+ )*(?:class|enum|mixin) ([^\\s<{]+)");
    private static final Pattern ADDR = Pattern.compile("^\\s*// \\*\\* addr: 0x([0-9a-f]+), size: (-?)0x([0-9a-f]+)");
    private static final Pattern CALL = Pattern.compile("\\bbl\\s+#0x([0-9a-f]+)");
    private static final Pattern PP = Pattern.compile("\\[pp\\+0x([0-9a-f]+)\\]");
    private static final Pattern POOL = Pattern.compile("^\\[pp\\+0x([0-9a-f]+)\\] (.*)$");

    /* loaded from: classes.dex */
    public interface Sink {
        void call(long j, long j2);

        void func(long j, long j2, String str, String str2, String str3, String str4);

        void obj(String str);

        void pool(long j, String str);

        void progress(int i);

        void ref(long j, long j2);
    }

    public static int parse(InputStream inputStream, Sink sink) throws IOException {
        ZipInputStream zipInputStream = new ZipInputStream(inputStream);
        int i = 0;
        while (true) {
            ZipEntry nextEntry = zipInputStream.getNextEntry();
            if (nextEntry != null) {
                String str = "/" + nextEntry.getName();
                if (!nextEntry.isDirectory()) {
                    if (str.contains("/asm/") && str.endsWith(".dart")) {
                        dart(read(zipInputStream), str.substring(str.indexOf("/asm/") + 5), sink);
                        i++;
                        if (i % 25 == 0) {
                            sink.progress(i);
                        }
                    } else if (str.endsWith("/pp.txt")) {
                        for (String str2 : read(zipInputStream).split("\n")) {
                            Matcher matcher = POOL.matcher(str2);
                            if (matcher.find()) {
                                sink.pool(Long.parseLong(matcher.group(1), 16), matcher.group(2));
                            }
                        }
                    } else if (str.endsWith("/objs.txt")) {
                        for (String str3 : read(zipInputStream).split("\n\n")) {
                            if (str3.trim().length() > 0) {
                                sink.obj(str3);
                            }
                        }
                    }
                }
            } else {
                return i;
            }
        }
    }

    private static String read(InputStream inputStream) throws IOException {
        ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
        byte[] bArr = new byte[16384];
        do {
            int read = inputStream.read(bArr);
            if (read > 0) {
                byteArrayOutputStream.write(bArr, 0, read);
            } else {
                return byteArrayOutputStream.toString("UTF-8");
            }
        } while (byteArrayOutputStream.size() <= 67108864);
        throw new IOException("Слишком большой файл в архиве");
    }

    private static void dart(String str, String str2, Sink sink) {
        int i;
        String[] split = str.split("\n");
        String str3 = "";
        String str4 = null;
        int i2 = 0;
        int i3 = 0;
        while (i3 < split.length) {
            String str5 = split[i3];
            Matcher matcher = LIB.matcher(str5);
            String group = matcher.find() ? matcher.group(1) : str2;
            Matcher matcher2 = CLS.matcher(str5);
            if (matcher2.find()) {
                str3 = matcher2.group(1);
            }
            if (str5.startsWith("  ") && !str5.startsWith("   ") && str5.trim().endsWith("{")) {
                str4 = str5.trim().substring(0, str5.trim().length() - 1).trim();
                i2 = i3;
            }
            Matcher matcher3 = ADDR.matcher(str5);
            if (str4 != null && matcher3.find()) {
                long parseLong = Long.parseLong(matcher3.group(1), 16);
                long parseLong2 = (matcher3.group(2).length() > 0 ? -1 : 1) * Long.parseLong(matcher3.group(3), 16);
                while (true) {
                    i = i3;
                    if (i >= split.length - 1 || split[i].equals("  }")) {
                        break;
                    } else {
                        i3 = i + 1;
                    }
                }
                StringBuilder sb = new StringBuilder();
                for (int i4 = i2; i4 <= i; i4++) {
                    sb.append(split[i4]).append('\n');
                }
                String sb2 = sb.toString();
                HashSet hashSet = new HashSet();
                Matcher matcher4 = CALL.matcher(sb2);
                while (matcher4.find()) {
                    long parseLong3 = Long.parseLong(matcher4.group(1), 16);
                    if (hashSet.add(Long.valueOf(parseLong3))) {
                        sink.call(parseLong, parseLong3);
                    }
                }
                hashSet.clear();
                Matcher matcher5 = PP.matcher(sb2);
                while (matcher5.find()) {
                    long parseLong4 = Long.parseLong(matcher5.group(1), 16);
                    if (hashSet.add(Long.valueOf(parseLong4))) {
                        sink.ref(parseLong, parseLong4);
                    }
                }
                if (sb2.length() > MAX_BODY) {
                    sb2 = sb2.substring(0, MAX_BODY);
                }
                sink.func(parseLong, parseLong2, group, str3, str4, sb2);
                str4 = null;
                i3 = i;
            }
            i3++;
            str2 = group;
        }
    }
}
