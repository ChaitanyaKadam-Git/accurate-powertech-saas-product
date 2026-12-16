package com.saas.quote;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Stores item photos. STORAGE=s3 uses the AWS default credential chain (IAM role on ECS/EC2); local is for dev. */
@Service
public class StorageService {
    @Value("${app.storage}") private String mode;
    @Value("${app.local-dir}") private String dir;
    @Value("${app.s3.bucket}") private String bucket;
    private S3Client s3;

    @PostConstruct
    void init() throws IOException {
        if (isS3()) s3 = S3Client.create();
        else Files.createDirectories(Path.of(dir));
    }

    private boolean isS3() { return "s3".equals(mode); }

    /** Validates it is a real image, shrinks to max 800px wide and re-encodes as JPEG (keeps the PDF small with 60+ photos). */
    public String save(Long uid, MultipartFile f) throws IOException { return save(uid, f, 800); }

    /** Same, with another width limit: site photos keep 1600px so details stay readable when opened full size. */
    public String save(Long uid, MultipartFile f, int maxWidth) throws IOException {
        BufferedImage src = decode(f);
        int w = Math.min(maxWidth, src.getWidth());
        int h = Math.max(1, src.getHeight() * w / src.getWidth());
        BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ImageIO.write(rgb, "jpg", bo);

        String key = uid + "/" + UUID.randomUUID() + ".jpg";
        if (isS3()) {
            s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType("image/jpeg").build(),
                    RequestBody.fromBytes(bo.toByteArray()));
        } else {
            Path p = path(key);
            Files.createDirectories(p.getParent());
            Files.write(p, bo.toByteArray());
        }
        return key;
    }

    /** Largest picture that is decoded: 40 megapixels (about 160 MB of memory while it is being shrunk). */
    static final long MAX_PIXELS = 40_000_000L;

    /**
     * Reads the size from the file header first: a small file can claim enormous dimensions, and decoding it would take
     * all the memory of the server.
     */
    private static BufferedImage decode(MultipartFile f) throws IOException {
        ResponseStatusException invalid = new ResponseStatusException(HttpStatus.BAD_REQUEST, "File is not a valid image");
        try (javax.imageio.stream.ImageInputStream in = ImageIO.createImageInputStream(new java.io.ByteArrayInputStream(f.getBytes()))) {
            java.util.Iterator<javax.imageio.ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw invalid;
            javax.imageio.ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                long w = reader.getWidth(0), h = reader.getHeight(0);
                if (w <= 0 || h <= 0) throw invalid;
                if (w * h > MAX_PIXELS)
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The picture is too large (" + w + " x " + h + "). Use one below 40 megapixels.");
                BufferedImage img = reader.read(0);
                if (img == null) throw invalid;
                return img;
            } finally { reader.dispose(); }
        } catch (ResponseStatusException e) { throw e;
        } catch (IOException | RuntimeException e) { throw invalid; }
    }

    public byte[] load(String key) throws IOException {
        if (isS3()) return s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build()).asByteArray();
        return Files.readAllBytes(path(key));
    }

    /** Removes a stored photo. A file that is already gone is not an error. */
    public void delete(String key) throws IOException {
        if (isS3()) s3.deleteObject(b -> b.bucket(bucket).key(key));
        else Files.deleteIfExists(path(key));
    }

    /** Exactly the shape save() writes: "<tenant id>/<uuid>.jpg". Anything else (for example "1/../2/x.jpg") is rejected. */
    private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("^(\\d+)/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.jpg$");

    /** Returns the key only if it is a valid key of this tenant, otherwise null. */
    public String own(Long uid, String key) {
        if (key == null) return null;
        java.util.regex.Matcher m = KEY.matcher(key);
        return m.matches() && m.group(1).equals(String.valueOf(uid)) ? key : null;
    }

    private Path path(String key) {
        Path base = Path.of(dir).toAbsolutePath().normalize();
        Path p = base.resolve(key).normalize();
        if (!p.startsWith(base)) throw new IllegalArgumentException("Bad key");   // blocks ../ tricks
        return p;
    }
}
