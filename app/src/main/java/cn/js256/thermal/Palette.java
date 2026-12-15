package cn.js256.thermal;

enum Palette {
    IRON("铁红", 0x08061c, 0x2b0c64, 0x6b1783, 0xb32268, 0xe9443b, 0xff8623, 0xffce44, 0xffffdd),
    WHITE("白热", 0x000000, 0xffffff),
    BLACK("黑热", 0xffffff, 0x000000),
    LAVA("熔岩", 0x0b0307, 0x390817, 0xa31117, 0xf14104, 0xffa201, 0xfff7b1),
    OCEAN("冰蓝", 0x030720, 0x0c338c, 0x0782c0, 0x31e1db, 0xf3ffff),
    RAINBOW("彩虹", 0x281554, 0x1c41b3, 0x14d6ff, 0x31db6f, 0xfbfa4a, 0xfe5a16, 0xaa0012),
    VIOLET("紫晶", 0x0d082a, 0x302c97, 0x9a48d7, 0xff869a, 0xfff3dc),
    GREEN("夜视", 0x030b0a, 0x09513c, 0x36c868, 0xddffae),
    AMBER("暖色", 0x130d20, 0x742440, 0xeb6826, 0xffbe5e, 0xfff8ce),
    ARCTIC("冷色", 0x05032f, 0x142ba0, 0x0087c2, 0x45f1fb, 0xf3faff),
    EMBER("火热", 0x020202, 0x510208, 0xd10707, 0xff6710, 0xffee2c, 0xffffff),
    LIME("锐利", 0x051327, 0x0045af, 0x1de2d9, 0xfaf3a2, 0xff3e42, 0x57062c),
    HIGHLIGHT("红热", 0x030303, 0x494949, 0x959595, 0xdddddd, 0xff6344, 0xff0303),
    SPECTRUM("光谱", 0x221156, 0x4445c0, 0x20bda1, 0x94e542, 0xffd72f, 0xff6511, 0xe2124e),
    COPPER("铜色", 0x000000, 0x48271c, 0xaa6142, 0xf09969, 0xffdbbc),
    FROST("冰火", 0x061250, 0x1772cd, 0xa1dcf7, 0xfff2cc, 0xff935f, 0xcd1420);

    final String title;
    final int[] colors = new int[256];

    Palette(String title, int... stops) {
        this.title = title;
        for (int i = 0; i < 256; i++) {
            float position = (stops.length - 1) * i / 255f;
            int left = Math.min((int)position, stops.length - 2);
            int color = 0xff000000;
            for (int shift = 0; shift <= 16; shift += 8) {
                int a = (stops[left] >> shift) & 255;
                int b = (stops[left + 1] >> shift) & 255;
                color |= Math.round(a + (b - a) * (position - left)) << shift;
            }
            colors[i] = color;
        }
    }
}
