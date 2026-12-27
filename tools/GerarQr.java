import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Desenha um QR (ou outro código) em PNG para testes. Uso: java -cp core.jar tools/GerarQr.java saida.png "texto" [FORMATO] */
public class GerarQr {
    public static void main(String[] args) throws Exception {
        BarcodeFormat format = args.length > 2 ? BarcodeFormat.valueOf(args[2]) : BarcodeFormat.QR_CODE;
        int height = format == BarcodeFormat.QR_CODE ? 600 : 240;
        BitMatrix m = new MultiFormatWriter().encode(args[1], format, 600, height);
        BufferedImage img = new BufferedImage(m.getWidth(), m.getHeight(), BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < m.getHeight(); y++) {
            for (int x = 0; x < m.getWidth(); x++) img.setRGB(x, y, m.get(x, y) ? 0x000000 : 0xFFFFFF);
        }
        ImageIO.write(img, "png", new File(args[0]));
    }
}
