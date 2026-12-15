package cn.js256.thermal;

import java.util.Locale;

/** Project a parallel rear camera onto a single plane, in portrait thermal pixels. */
final class CameraAlignment {
    // Approximate mounts, measured from the top left when looking at the phone's back.
    // All dimensions are in mm. The probe is centered below the USB-C port.
    enum Phone {
        X300("vivo X300", 71.92f, 150.57f, 22, 31),
        X300_PRO("vivo X300 Pro", 75.48f, 161.98f, 27, 42),
        MI17("小米 17", 71.8f, 151.1f, 15, 15),
        S26_ULTRA("Galaxy S26 Ultra", 78.1f, 163.6f, 15, 33),
        GENERIC("通用机型", 74, 158, 20, 30);

        final String label;
        final float baselineX, baselineY;

        Phone(String label, float width, float height, float left, float top) {
            this.label = label;
            // Horizontal coordinates reverse when looking from the screen.
            baselineX = width / 2 - left;
            baselineY = top - height - 12;
        }

        static Phone forModel(String model) {
            String name = model.toUpperCase(Locale.ROOT).replace(" ", "");
            if (name.startsWith("SM-S948")) return S26_ULTRA;
            return switch (name) {
                case "V2509A", "V2515", "VIVOX300", "X300" -> X300;
                case "V2502A", "V2502DA", "V2514", "VIVOX300PRO", "X300PRO" -> X300_PRO;
                case "25113PN0EC", "25113PN0EG", "25113PN0EI", "XIAOMI17" -> MI17;
                case "GALAXYS26ULTRA" -> S26_ULTRA;
                default -> GENERIC;
            };
        }
    }

    // The long-edge field of view is an initial estimate. Pinching refines this focal length.
    private static final float INITIAL_FOCAL = (float)(128 / Math.tan(Math.toRadians(28)));
    final Phone phone;
    int opacity = 40;
    int distanceCm = 100;
    float shiftX, shiftY, scale = 1;

    CameraAlignment(String model) {
        phone = Phone.forModel(model);
    }

    float focal() { return INITIAL_FOCAL * scale; }

    private float parallax(float baseline) {
        return distanceCm == 0 ? 0 : baseline * focal() / (distanceCm * 10);
    }

    float x() { return shiftX + parallax(phone.baselineX); }
    float y() { return shiftY + parallax(phone.baselineY); }

    // Gesture coordinates are relative to the optical center, in the phone's natural orientation.
    void adjust(float fromX, float fromY, float toX, float toY, float magnification) {
        float next = Math.max(.5f, Math.min(2.5f, scale * magnification));
        float factor = next / scale;
        shiftX = Math.max(-192, Math.min(192, toX + (shiftX - fromX) * factor));
        shiftY = Math.max(-256, Math.min(256, toY + (shiftY - fromY) * factor));
        scale = next;
    }

    void reset() {
        scale = 1;
        shiftX = shiftY = 0;
    }
}
