package me.kemikgolem;

/**
 * Golemin bir andaki duruşu. Açılar derece.
 * Kol/bacak "SP/leg" pozitif = ileri sallanma, "SR" pozitif = dışa açılma,
 * "El" pozitif = dirsekten öne bükülme, torsoPitch pozitif = öne eğilme,
 * headPitch pozitif = aşağı bakma, torsoYaw pozitif = sola dönme.
 */
final class Pose {
    float bodyY;
    float torsoPitch, torsoRoll, torsoYaw;
    float headPitch, headYaw;
    float lSP, lSR, lEl;   // sol kol (boss'un solu)
    float rSP, rSR, rEl;   // sağ kol
    float lLeg, rLeg;
    float core = 1f;       // kalp çekirdeği parlama/ölçek çarpanı

    static Pose neutral() {
        Pose p = new Pose();
        p.lSR = 10f;
        p.rSR = 10f;
        p.lEl = 8f;
        p.rEl = 8f;
        return p;
    }

    Pose arms(float sp, float sr, float el) {
        lSP = sp;
        rSP = sp;
        lSR = sr;
        rSR = sr;
        lEl = el;
        rEl = el;
        return this;
    }

    Pose legs(float l, float r) {
        lLeg = l;
        rLeg = r;
        return this;
    }
}
