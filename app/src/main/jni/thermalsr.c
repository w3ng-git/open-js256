#include <math.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

// Coordinates are in detector pixels. A valid sample is Kelvin * 16, zero
// denotes missing data. The reconstructed field is used only for rendering.
enum { W = 192, H = 256, N = W*H, STRIDE = 2*W, PREVIOUS = 3, RADIUS = 4 };

typedef struct {
    float previous[PREVIOUS][N];
    int available;
    float field[4*N], correction[4*N], weight[4*N];
} Workspace;

typedef struct {
    const float *samples;
    float dx, dy;
} Observation;

static float clamp(float value, float low, float high) {
    return fmaxf(low, fminf(high, value));
}

// Search for a small hand displacement. A robust cost limits the influence
// of objects moving independently of the background.
static float mismatch(const float *current, const float *past, int dx, int dy) {
    float sum = 0;
    int valid = 0;
    for (int y = 6; y < H-6; y += 4) {
        for (int x = 6; x < W-6; x += 4) {
            int i = y*W+x;
            float a = current[i], b = past[i+dy*W+dx];
            if (!a || !b) continue;
            sum += fminf(fabsf(a-b), 24.f);
            valid++;
        }
    }
    return valid < 1200 ? INFINITY : sum / valid;
}

static bool align(const float *current, Observation *obs) {
    const float *past = obs->samples;
    float best = mismatch(current, past, 0, 0);
    int sx = 0, sy = 0;
    for (int y = -RADIUS; y <= RADIUS; y++) {
        for (int x = -RADIUS; x <= RADIUS; x++) {
            if (x == 0 && y == 0) continue;
            float cost = mismatch(current, past, x, y);
            if (cost < best) {
                sx = x;
                sy = y;
                best = cost;
            }
        }
    }
    if (best > 8 || abs(sx) == RADIUS || abs(sy) == RADIUS) return false;

    // Robust least squares on spatial gradients refines the integer
    // displacement. Reject low contrast and one-dimensional texture.
    double xx = 0, xy = 0, yy = 0, xt = 0, yt = 0;
    for (int y = 6; y < H-6; y += 2) {
        for (int x = 6; x < W-6; x += 2) {
            int i = y*W+x;
            const float *p = past+i+sy*W+sx;
            if (!current[i] || !p[0] || !p[-1] || !p[1] || !p[-W] || !p[W]) continue;
            float gx = (p[1]-p[-1])*0.5f, gy = (p[W]-p[-W])*0.5f;
            float delta = current[i]-p[0];
            float magnitude = gx*gx+gy*gy;
            if (magnitude < 9 || delta*delta > magnitude + 64) continue;
            float weight = 1.f / (64 + magnitude);
            xx += weight*gx*gx;
            xy += weight*gx*gy;
            yy += weight*gy*gy;
            xt += weight*gx*delta;
            yt += weight*gy*delta;
        }
    }
    double determinant = xx*yy - xy*xy;
    if (determinant < 4*(xx+yy)+1) return false;
    float u = (float)((yy*xt-xy*yt)/determinant);
    float v = (float)((xx*yt-xy*xt)/determinant);
    if (fabsf(u) > .75f || fabsf(v) > .75f || u*u+v*v < .008f) return false;
    obs->dx = sx+u;
    obs->dy = sy+v;
    return true;
}

// Seed the grid at the correct half-pixel offset. Ignore missing neighbours.
static void initialize(float *field, const float *current) {
    for (int y = 0; y < H; y++) {
        for (int x = 0; x < W; x++) {
            int i = y*W+x;
            float center = current[i];
            for (int v = 0; v < 2; v++) {
                int iy = y + (v ? 1 : -1);
                if (iy < 0 || iy >= H) iy = y;
                for (int u = 0; u < 2; u++) {
                    int ix = x + (u ? 1 : -1);
                    if (ix < 0 || ix >= W) ix = x;
                    float a = current[y*W+ix], b = current[iy*W+x], c = current[iy*W+ix];
                    float sum = 9*center + 3*(a ? a : center) + 3*(b ? b : center) + (c ? c : center);
                    field[(2*y+v)*STRIDE+2*x+u] = center ? sum / 16.f : 0.f;
                }
            }
        }
    }
}

// Forward project onto a shifted detector footprint, then back-project the
// temperature residual. Moving hot spots and shutter transitions are outliers.
static void project(Workspace *w, const Observation *obs, bool reference) {
    float offsetX = .5f - 2*obs->dx, offsetY = .5f - 2*obs->dy;
    int left = (int)floorf(offsetX), top = (int)floorf(offsetY);
    float u = offsetX-left, v = offsetY-top;
    const float area[4] = {(1-u)*(1-v), u*(1-v), (1-u)*v, u*v};
    const int offsets[4] = {0, 1, STRIDE, STRIDE+1};
    for (int y = 0; y < H; y++) {
        int row = 2*y+top;
        if (row < 0 || row+1 >= 2*H) continue;
        for (int x = 0; x < W; x++) {
            int col = 2*x+left;
            float sample = obs->samples[y*W+x];
            if (!sample || col < 0 || col+1 >= STRIDE) continue;
            int first = row*STRIDE+col;
            const float *p = w->field+first;
            if (!p[0] || !p[1] || !p[STRIDE] || !p[STRIDE+1]) continue;
            float predicted = area[0]*p[0]+area[1]*p[1]+area[2]*p[STRIDE]+area[3]*p[STRIDE+1];
            float residual = sample-predicted;
            float confidence = 1.f;
            if (!reference) {
                float span = fabsf(p[0]-p[STRIDE+1])+fabsf(p[1]-p[STRIDE]);
                float limit = 6.f + .40f*span;
                if (fabsf(residual) >= limit) continue;
                confidence = 1.f - residual*residual/(limit*limit);
            }
            for (int k = 0; k < 4; k++) {
                int j = first + offsets[k];
                float contribution = confidence*area[k];
                w->correction[j] += contribution*residual;
                w->weight[j] += contribution;
            }
        }
    }
}

// A 2x2 diagonal difference cancels linear ramps and axis-aligned edges.
// Its median absolute value is about 1.35 sigma for independent Gaussian noise.
// Sample a sparse grid and bound the range to 0.375..1.5 C.
static float noise_range(const float *current) {
    int histogram[7] = {0};
    int count = 0;
    for (int y = 0; y < H-1; y += 5) {
        for (int x = 0; x < W-1; x += 5) {
            const float *p = current + y*W+x;
            if (!p[0] || !p[1] || !p[W] || !p[W+1]) continue;
            float residual = fabsf((p[0]-p[1]) - (p[W]-p[W+1]));
            histogram[(int)fminf(6, residual+.5f)]++;
            count++;
        }
    }
    int cumulative = 0;
    for (int i = 0; i <= 6; i++) {
        cumulative += histogram[i];
        if (2*cumulative >= count) return fmaxf(6, 4*i);
    }
    return 6;
}

// Smooth flat regions without averaging across sharp edges or isolated hot spots.
// Reuse the reconstruction scratch buffer before building the 2x grid.
static void denoise(Workspace *w, float *current) {
    float *filtered = w->field;
    float slope = 2.f/noise_range(current);
    for (int y = 0; y < H; y++) {
        for (int x = 0; x < W; x++) {
            int i = y*W+x;
            float center = current[i];
            if (!center) {
                filtered[i] = 0;
                continue;
            }
            float sum = 0, weight = 0;
            for (int dy = -1; dy <= 1; dy++) {
                if (y+dy < 0 || y+dy >= H) continue;
                for (int dx = -1; dx <= 1; dx++) {
                    if (x+dx < 0 || x+dx >= W) continue;
                    float sample = current[i+dy*W+dx];
                    if (!sample) continue;
                    float difference = fabsf(sample-center);
                    float confidence = clamp(2.f - difference*slope, 0, 1);
                    sum += confidence*sample;
                    weight += confidence;
                }
            }
            float value = sum/weight;
            // Limit history to stable pixels. A change of 0.25 C or more
            // immediately replaces the previous value, even on a static camera.
            if (w->available && w->previous[0][i]) {
                float delta = w->previous[0][i]-value;
                value += .6f*fmaxf(0, 1.f-delta*delta/16.f)*delta;
            }
            filtered[i] = value;
        }
    }
    memcpy(current, filtered, N*sizeof(float));
}

static int reconstruct(Workspace *w, const float *current, float *output) {
    Observation frames[1+PREVIOUS] = {{current, 0, 0}};
    int count = 1;
    for (int n = 0; n < w->available; n++) {
        Observation candidate = {w->previous[n], 0, 0};
        if (align(current, &candidate)) frames[count++] = candidate;
    }
    initialize(w->field, current);
    int passes = count > 1 ? 3 : 1;
    for (int pass = 0; pass < passes; pass++) {
        memset(w->weight, 0, sizeof(w->weight));
        memset(w->correction, 0, sizeof(w->correction));
        for (int n = 0; n < count; n++) project(w, &frames[n], n == 0);
        for (int j = 0; j < 4*N; j++) {
            w->field[j] += .85f*w->correction[j]/fmaxf(.25f,w->weight[j]);
        }
    }
    // Constrain each subpixel to observed temperatures in the current
    // neighbourhood. Never create readings for invalid detector sites.
    for (int y = 0; y < H; y++) {
        for (int x = 0; x < W; x++) {
            int i = y*W+x;
            float low = current[i], high = current[i];
            if (low) {
                for (int dy = -1; dy <= 1; dy++) {
                    if (y+dy < 0 || y+dy >= H) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        if (x+dx < 0 || x+dx >= W) continue;
                        float value = current[i+dy*W+dx];
                        if (value && value < low) low = value;
                        if (value > high) high = value;
                    }
                }
            }
            for (int r = 0; r < 2; r++) {
                int j = (2*y+r)*STRIDE+2*x;
                output[j] = clamp(w->field[j], low, high);
                output[j+1] = clamp(w->field[j+1], low, high);
            }
        }
    }
    return count;
}

#ifdef __ANDROID__
#include <jni.h>

JNIEXPORT jint JNICALL Java_cn_js256_thermal_ThermalFusion_capacity(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return sizeof(Workspace);
}

JNIEXPORT jint JNICALL Java_cn_js256_thermal_ThermalFusion_process(
        JNIEnv *env, jclass cls, jobject memory, jfloatArray samples, jfloatArray output,
        jboolean reset, jboolean frozen) {
    (void)cls;
    Workspace *w = (*env)->GetDirectBufferAddress(env, memory);
    if (!w || (*env)->GetDirectBufferCapacity(env, memory) < (jlong)sizeof(*w)
            || (*env)->GetArrayLength(env, samples) != N
            || (output && (*env)->GetArrayLength(env, output) != 4*N)) return 0;
    jfloat *in = (*env)->GetFloatArrayElements(env, samples, NULL);
    if (!in) return 0;
    if (reset) w->available = 0;
    if (!frozen) denoise(w, in);
    jfloat *out = output ? (*env)->GetFloatArrayElements(env, output, NULL) : NULL;
    int used = 0;
    if (out) {
        used = reconstruct(w, in, out);
        (*env)->ReleaseFloatArrayElements(env, output, out, 0);
    }
    if (!frozen) {
        memmove(w->previous[1], w->previous[0], (PREVIOUS-1)*sizeof(w->previous[0]));
        memcpy(w->previous[0], in, sizeof(w->previous[0]));
        if (w->available < PREVIOUS) w->available++;
    }
    (*env)->ReleaseFloatArrayElements(env, samples, in, 0);
    return used;
}
#endif
