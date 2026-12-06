package br.ufla.gat108.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import br.ufla.gat108.R;

/**
 * Gráfico do módulo da aceleração |a| (m/s²) dos últimos ~10 s, com a linha de g e o limiar de impacto.
 * É o que permite ENXERGAR um teste de queda: a queda livre aparece como um vale perto de zero, o impacto como
 * um pico acima da linha vermelha e a imobilidade como um traço plano sobre a linha de g.
 * Desenho puro em Canvas, sem biblioteca.
 */
public class AccelWaveView extends View {

    private static final float G = 9.81f;
    private float[] mags = new float[0];
    private int count;
    private float threshold = 28f;
    private float yMax = 45f;

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thr = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    public AccelWaveView(Context c) { this(c, null); }

    public AccelWaveView(Context c, @Nullable AttributeSet a) {
        super(c, a);
        float d = getResources().getDisplayMetrics().density;
        line.setColor(ContextCompat.getColor(c, R.color.wave_line));
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.6f * d);
        line.setStrokeJoin(Paint.Join.ROUND);
        grid.setColor(ContextCompat.getColor(c, R.color.wave_grid));
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(1f * d);
        grid.setPathEffect(new DashPathEffect(new float[]{8 * d, 6 * d}, 0));
        thr.setColor(ContextCompat.getColor(c, R.color.wave_threshold));
        thr.setStyle(Paint.Style.STROKE);
        thr.setStrokeWidth(1.4f * d);
        text.setColor(ContextCompat.getColor(c, R.color.text_secondary));
        text.setTextSize(10f * d);
    }

    /** @param data módulos em m/s², do mais antigo ao mais recente (somente os n primeiros valem) */
    public void setData(float[] data, int n, float impactThreshold) {
        this.mags = data;
        this.count = n;
        this.threshold = impactThreshold;
        float peak = 0;
        for (int i = 0; i < n; i++) {
            peak = Math.max(peak, data[i]);
        }
        this.yMax = Math.max(45f, peak * 1.1f);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float padL = 34f * getResources().getDisplayMetrics().density, padT = 6f, padB = 6f;
        float plotW = w - padL - 4f, plotH = h - padT - padB;

        float yG = yFor(G, padT, plotH);
        float yT = yFor(threshold, padT, plotH);
        canvas.drawLine(padL, yG, w, yG, grid);
        canvas.drawLine(padL, yT, w, yT, thr);
        canvas.drawText("g", 4f, yG + 4f, text);
        canvas.drawText(String.format(java.util.Locale.US, "%.0f", threshold), 4f, yT + 4f, text);
        canvas.drawText("0", 4f, padT + plotH, text);

        if (count < 2) {
            return;
        }
        path.reset();
        for (int i = 0; i < count; i++) {
            float x = padL + plotW * i / (float) Math.max(1, count - 1);
            float y = yFor(mags[i], padT, plotH);
            if (i == 0) {
                path.moveTo(x, y);
            } else {
                path.lineTo(x, y);
            }
        }
        canvas.drawPath(path, line);
    }

    private float yFor(float v, float padT, float plotH) {
        float clamped = Math.max(0f, Math.min(yMax, v));
        return padT + plotH * (1f - clamped / yMax);
    }
}
