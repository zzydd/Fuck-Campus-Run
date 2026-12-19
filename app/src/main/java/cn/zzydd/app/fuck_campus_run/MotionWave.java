package cn.zzydd.app.fuck_campus_run;

//【设备坐标系】行进角从正北顺时针计，Android 绕 Z 轴的正旋转方向相反。
final class MotionWave {
    final float[] linear, gravity, acceleration, magnetic, gyro, rotation;
    final float azimuth, pitch;

    MotionWave(RunMotion.State motion, long ageNs) {
        double age = Math.max(0, ageNs / 1e9);
        RunMotion.Curve gait = motion.gaitAt(age);
        RunMotion.Curve amplitude = motion.swingAt(age);
        RunMotion.Curve direction = motion.directionAt(age);
        double phase = 2 * Math.PI * gait.value(), omega = 2 * Math.PI * gait.velocity();
        double swing = amplitude.value(), swingRate = amplitude.velocity();
        double sway = Math.sin(phase / 2) * swing;
        double heading = Math.toRadians(direction.value()) + 0.03 * sway;
        double headingRate = Math.toRadians(direction.velocity())
                + 0.03 * (0.5 * omega * Math.cos(phase / 2) * swing + Math.sin(phase / 2) * swingRate);
        double tilt = Math.toRadians(25) + 0.04 * swing * Math.sin(phase);
        double tiltRate = 0.04 * (omega * swing * Math.cos(phase) + swingRate * Math.sin(phase));
        double ct = Math.cos(tilt), st = Math.sin(tilt);
        azimuth = (float) ((Math.toDegrees(heading) + 360) % 360);
        pitch = (float) -Math.toDegrees(tilt);
        gravity = vector(0, 9.80665 * st, 9.80665 * ct);
        double vertical = 1.45 * swing * Math.sin(phase);
        double forward = 0.3 * swing * Math.cos(phase);
        linear = gait.velocity() == 0 ? vector(0, 0, 0)
                : vector(0.36 * sway, forward * ct + vertical * st, vertical * ct - forward * st);
        acceleration = vector(linear[0], linear[1] + gravity[1], linear[2] + gravity[2]);
        double north = 23 * Math.cos(heading);
        magnetic = vector(-23 * Math.sin(heading), north * ct - 39 * st, -north * st - 39 * ct);
        gyro = vector(tiltRate, -headingRate * st, -headingRate * ct);
        double cy = Math.cos(heading / 2), sy = Math.sin(heading / 2);
        double cp = Math.cos(tilt / 2), sp = Math.sin(tilt / 2);
        rotation = new float[]{(float) (cy * sp), (float) (-sy * sp), (float) (-sy * cp),
                (float) (cy * cp), (float) Math.toRadians(5)};
    }

    private static float[] vector(double x, double y, double z) {
        return new float[]{(float) x, (float) y, (float) z};
    }
}
