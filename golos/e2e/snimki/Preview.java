// GOLOS K36: a small JPEG copy of a screenshot, for the log of golos-k36-snimki.yml (Java's own image classes only).
// Usage: java golos/e2e/snimki/Preview.java <in.png> <out.jpg> <width>
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public class Preview {
    public static void main(String[] args) throws Exception {
        BufferedImage in = ImageIO.read(new File(args[0]));
        int width = Integer.parseInt(args[2]);
        int height = Math.max(1, in.getHeight() * width / in.getWidth());
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(in, 0, 0, width, height, null);
        g.dispose();
        ImageIO.write(out, "jpg", new File(args[1]));
    }
}
