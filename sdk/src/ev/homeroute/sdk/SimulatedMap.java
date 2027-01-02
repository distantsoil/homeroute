// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import android.graphics.Canvas;
import android.graphics.Paint;

/** Shared synthetic picture. Never reads phone data. */
final class SimulatedMap {
    private static final int WIDTH = MapSession.SOURCE_WIDTH;
    private static final int HEIGHT = MapSession.SOURCE_HEIGHT;
    private static final float[] ROUTE_X = {124, 280, 534, 694};
    private static final float[] ROUTE_Y = {548, 366, 366, 174};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    void draw(Canvas canvas, double seconds) {
        paint.setColor(0xff14242e);
        canvas.drawRect(0, 0, WIDTH, HEIGHT, paint);
        paint.setColor(0xff25453e);
        canvas.drawRect(40, 54, 273, 257, paint);
        canvas.drawRect(568, 458, 786, 658, paint);
        paint.setColor(0xff354b55);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(13);
        for (int x = 81; x < WIDTH; x += 95) canvas.drawLine(x, 0, x, HEIGHT, paint);
        for (int y = 84; y < HEIGHT; y += 94) canvas.drawLine(0, y, WIDTH, y, paint);
        paint.setColor(0xff4a606b);
        paint.setStrokeWidth(25);
        canvas.drawLine(46, 627, 746, 106, paint);
        canvas.drawLine(0, 366, WIDTH, 366, paint);

        paint.setColor(0xff10232c);
        drawRoute(canvas, 29);
        paint.setColor(0xff5ddcca);
        drawRoute(canvas, 15);
        double progress = (seconds % 7) / 7 * (ROUTE_X.length - 1);
        int segment = (int) progress;
        float fraction = (float) (progress - segment);
        float x = ROUTE_X[segment] + fraction * (ROUTE_X[segment + 1] - ROUTE_X[segment]);
        float y = ROUTE_Y[segment] + fraction * (ROUTE_Y[segment + 1] - ROUTE_Y[segment]);
        paint.setColor(0xff0b141b);
        canvas.drawCircle(x, y, 23, paint);
        paint.setColor(0xfff1fffc);
        canvas.drawCircle(x, y, 15, paint);

        paint.setColor(0xff101a23);
        canvas.drawRect(243, 13, 589, 62, paint);
        paint.setColor(0xfff1fffc);
        paint.setTextSize(30);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("SIMULATED MAP", WIDTH / 2f, 48, paint);
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("TL", 18, 41, paint);
        canvas.drawText("BL", 18, HEIGHT - 17, paint);
        paint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("TR", WIDTH - 18, 41, paint);
        canvas.drawText("BR", WIDTH - 18, HEIGHT - 17, paint);
    }

    private void drawRoute(Canvas canvas, float strokeWidth) {
        paint.setStrokeWidth(strokeWidth);
        for (int i = 1; i < ROUTE_X.length; i++) {
            canvas.drawLine(ROUTE_X[i - 1], ROUTE_Y[i - 1], ROUTE_X[i], ROUTE_Y[i], paint);
        }
    }
}
