package opendoja.host;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

final class JamGameClassLoaderFactory {
    private JamGameClassLoaderFactory() {
    }

    static URLClassLoader create(Path gameJarPath, ClassLoader parent) {
        if (gameJarPath == null) {
            throw new IllegalArgumentException("gameJarPath must not be null");
        }
        try {
            String encodedFileUrl = gameJarPath.toAbsolutePath().normalize().toUri().toASCIIString().replace("!", "%21");
            return new URLClassLoader(new URL[]{new URL(encodedFileUrl)}, parent) {
                @Override
                public InputStream getResourceAsStream(String name) {
                    // Keitai commonly assume a single read(byte[]) fills a resource
                    // buffer. A ZIP inflater can return a short read in the middle of an entry,
                    // corrupting the next length/offset a game parses
                    try (InputStream in = super.getResourceAsStream(name)) {
                        return in == null ? null : new ByteArrayInputStream(in.readAllBytes());
                    } catch (IOException exception) {
                        return null;
                    }
                }
            };
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException("Could not create class loader for " + gameJarPath, e);
        }
    }
}
