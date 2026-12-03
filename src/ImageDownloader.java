import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


public class ImageDownloader {

    private static final int TIMEOUT_CONEXION_MS = 10_000;
    private static final int TIMEOUT_LECTURA_MS = 15_000;
    private static final long MAX_BYTES_IMAGEN = 10L * 1024 * 1024;
    private static final long MAX_BYTES_HTML = 5L * 1024 * 1024;
    private static final int MAX_REDIRECCIONES = 5;
    private static final String USER_AGENT = "ImageDownloader/1.0 (practica academica)";

    private static final Map<String, String> EXTENSIONES = Map.of(
            "image/png", "png",
            "image/jpeg", "jpg",
            "image/gif", "gif",
            "image/webp", "webp");


    private static final Pattern IMG_PATTERN =
            Pattern.compile("<img\\b[^>]*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SRC_PATTERN =
            Pattern.compile("\\bsrc\\s*=\\s*([\"'])(.*?)\\1",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CHARSET_PATTERN =
            Pattern.compile("charset\\s*=\\s*\"?([\\w\\-]+)\"?", Pattern.CASE_INSENSITIVE);


    record Resultado(String url, String archivo, String estado, long bytes, boolean exito) { }

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Uso: java ImageDownloader <URL> [directorio]");
            return;
        }

        URL urlPagina = validarURL(args[0]);
        if (urlPagina == null) {
            return;
        }
        Path directorio = Path.of(args.length == 2 ? args[1] : "imagenes");

        System.out.println("ImageDownloader");
        System.out.println("---------------------------------------");
        System.out.println("Conectando con: " + urlPagina);
        System.out.println();

        String html = obtenerHTML(urlPagina);
        if (html == null) {
            return;
        }

        System.out.println();
        System.out.println("Analizando documento HTML...");
        Set<String> referencias = extraerImagenes(html);


        Set<URL> imagenes = new LinkedHashSet<>();
        for (String ref : referencias) {
            try {
                imagenes.add(resolverImagen(urlPagina, ref));
            } catch (Exception e) {
                System.err.println("  Referencia ignorada (" + ref + "): " + e.getMessage());
            }
        }

        System.out.println();
        System.out.println("Imágenes encontradas: " + imagenes.size());
        System.out.println();

        List<Resultado> resultados = new ArrayList<>();
        int numero = 1;
        for (URL img : imagenes) {
            Resultado r = descargarImagen(img, directorio, numero);
            resultados.add(r);
            String nombre = r.exito() ? r.archivo() : nombreCorto(img);
            System.out.printf("[%d/%d] %s ............... %s%n",
                    numero, imagenes.size(), nombre, r.exito() ? "OK" : "ERROR (" + r.estado() + ")");
            numero++;
        }

        long ok = resultados.stream().filter(Resultado::exito).count();
        System.out.println();
        System.out.println("---------------------------------------");
        System.out.println("Descargas exitosas: " + ok);
        System.out.println("Descargas fallidas: " + (resultados.size() - ok));
        System.out.println("Directorio: " + directorio.toAbsolutePath());

        if (!resultados.isEmpty()) {
            guardarCSV(resultados, directorio.resolve("descargas.csv"));
        }
    }

    public static URL validarURL(String argumento) {
        try {
            URI uri = URI.create(argumento.trim());
            String esquema = uri.getScheme();
            if (esquema == null
                    || !(esquema.equalsIgnoreCase("http") || esquema.equalsIgnoreCase("https"))) {
                System.err.println("Protocolo no admitido: solo se permite http o https.");
                return null;
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                System.err.println("La URL no contiene un servidor válido.");
                return null;
            }
            return uri.toURL();
        } catch (IllegalArgumentException e) {
            System.err.println("URL inválida: " + e.getMessage());
        } catch (java.net.MalformedURLException e) {
            System.err.println("URL no admitida: " + e.getMessage());
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static HttpURLConnection abrirConexion(URL url) throws IOException {
        URL actual = url;
        for (int i = 0; i <= MAX_REDIRECCIONES; i++) {
            URLConnection uc = actual.openConnection();
            if (!(uc instanceof HttpURLConnection conn)) {
                throw new IOException("La URL no usa HTTP/HTTPS");
            }
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_CONEXION_MS);
            conn.setReadTimeout(TIMEOUT_LECTURA_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);

            int codigo = conn.getResponseCode();
            if (codigo >= 300 && codigo < 400 && codigo != 304) {
                String destino = conn.getHeaderField("Location");
                conn.disconnect();
                if (destino == null) {
                    throw new IOException("Redirección HTTP " + codigo + " sin cabecera Location");
                }
                URL nueva = new URL(actual, destino);
                String proto = nueva.getProtocol();
                if (!proto.equals("http") && !proto.equals("https")) {
                    throw new IOException("Redirección a protocolo no admitido: " + proto);
                }
                actual = nueva;
                continue;
            }
            return conn;
        }
        throw new IOException("Demasiadas redirecciones");
    }


    public static String obtenerHTML(URL url) {
        HttpURLConnection conn = null;
        try {
            conn = abrirConexion(url);
            int codigo = conn.getResponseCode();
            String tipo = conn.getContentType();
            System.out.println("Código HTTP: " + codigo);
            System.out.println("Tipo de contenido: " + tipo);

            if (codigo < 200 || codigo >= 300) {
                System.err.println("El servidor respondió con error HTTP " + codigo);
                return null;
            }
            if (tipo != null && !tipo.toLowerCase(Locale.ROOT).contains("html")) {
                System.err.println("Advertencia: el contenido no parece HTML.");
            }

            Charset charset = detectarCharset(tipo);
            try (InputStream in = conn.getInputStream()) {
                byte[] datos = leerBytes(in, MAX_BYTES_HTML);
                return new String(datos, charset);
            }
        } catch (java.net.SocketTimeoutException e) {
            System.err.println("Tiempo de espera agotado: " + e.getMessage());
        } catch (java.net.UnknownHostException e) {
            System.err.println("Servidor no encontrado: " + e.getMessage());
        } catch (IOException e) {
            System.err.println("Error de red: " + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }

    private static Charset detectarCharset(String contentType) {
        if (contentType != null) {
            Matcher m = CHARSET_PATTERN.matcher(contentType);
            if (m.find()) {
                try {
                    return Charset.forName(m.group(1));
                } catch (Exception ignorada) {

                }
            }
        }
        return StandardCharsets.UTF_8;
    }


    private static byte[] leerBytes(InputStream in, long maximo) throws IOException {
        ByteArrayOutputStream salida = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int leidos;
        while ((leidos = in.read(buffer)) != -1) {
            total += leidos;
            if (total > maximo) {
                throw new IOException("El documento supera el límite de " + maximo + " bytes");
            }
            salida.write(buffer, 0, leidos);
        }
        return salida.toByteArray();
    }

    public static Set<String> extraerImagenes(String html) {
        Set<String> referencias = new LinkedHashSet<>();
        Matcher imgMatcher = IMG_PATTERN.matcher(html);
        while (imgMatcher.find()) {
            String etiqueta = imgMatcher.group();
            Matcher srcMatcher = SRC_PATTERN.matcher(etiqueta);
            if (srcMatcher.find()) {
                String src = srcMatcher.group(2).trim().replace("&amp;", "&");
                if (!src.isEmpty()) {
                    referencias.add(src);
                }
            }
        }
        return referencias;
    }


    @SuppressWarnings("deprecation")
    public static URL resolverImagen(URL urlPagina, String referencia) throws Exception {
        if (referencia == null || referencia.isBlank()) {
            throw new IllegalArgumentException("referencia vacía");
        }
        String ref = referencia.trim();
        String minus = ref.toLowerCase(Locale.ROOT);
        if (minus.startsWith("data:") || minus.startsWith("javascript:")) {
            throw new IllegalArgumentException("esquema no admitido");
        }
        URL resuelta = new URL(urlPagina, ref);
        String proto = resuelta.getProtocol();
        if (!proto.equals("http") && !proto.equals("https")) {
            throw new IllegalArgumentException("solo se admite HTTP/HTTPS");
        }
        return resuelta;
    }

    public static Resultado descargarImagen(URL urlImagen, Path directorio, int numero) {
        String u = urlImagen.toString();
        HttpURLConnection conn = null;
        Path destino = null;
        try {
            Files.createDirectories(directorio);
            conn = abrirConexion(urlImagen);

            int codigo = conn.getResponseCode();
            if (codigo < 200 || codigo >= 300) {
                return new Resultado(u, "—", "Error HTTP " + codigo, 0, false);
            }

            String tipo = conn.getContentType();
            if (tipo == null) {
                return new Resultado(u, "—", "Sin tipo de contenido", 0, false);
            }
            String mime = tipo.split(";")[0].trim().toLowerCase(Locale.ROOT);
            if (!mime.startsWith("image/")) {
                return new Resultado(u, "—", "No es imagen (" + mime + ")", 0, false);
            }
            String extension = EXTENSIONES.get(mime);
            if (extension == null) {
                return new Resultado(u, "—", "Tipo no soportado (" + mime + ")", 0, false);
            }

            long declarado = conn.getContentLengthLong();
            if (declarado > MAX_BYTES_IMAGEN) {
                return new Resultado(u, "—", "Supera 10 MB", 0, false);
            }

            destino = nombreLibre(directorio, numero, extension);


            long total = 0;
            try (InputStream in = conn.getInputStream();
                 OutputStream out = Files.newOutputStream(destino, StandardOpenOption.CREATE_NEW)) {
                byte[] buffer = new byte[8192];
                int leidos;
                while ((leidos = in.read(buffer)) != -1) {
                    total += leidos;
                    if (total > MAX_BYTES_IMAGEN) {
                        throw new IOException("Supera 10 MB");
                    }
                    out.write(buffer, 0, leidos);
                }
            }
            return new Resultado(u, destino.getFileName().toString(), "Correcto", total, true);

        } catch (IOException e) {
            borrarParcial(destino);
            return new Resultado(u, "—", "Error: " + e.getMessage(), 0, false);
        } catch (RuntimeException e) {
            borrarParcial(destino);
            return new Resultado(u, "—", "Error inesperado: " + e, 0, false);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static Path nombreLibre(Path directorio, int numero, String extension) {
        String base = String.format("imagen_%03d", numero);
        Path candidato = directorio.resolve(base + "." + extension);
        int sufijo = 1;
        while (Files.exists(candidato)) {
            candidato = directorio.resolve(base + "_" + sufijo + "." + extension);
            sufijo++;
        }
        return candidato;
    }

    private static void borrarParcial(Path archivo) {
        if (archivo != null) {
            try {
                Files.deleteIfExists(archivo);
            } catch (IOException ignorada) {
            }
        }
    }

    private static String nombreCorto(URL url) {
        String ruta = url.getPath();
        int i = ruta.lastIndexOf('/');
        String nombre = (i >= 0) ? ruta.substring(i + 1) : ruta;
        return nombre.isEmpty() ? url.getHost() : nombre;
    }

    private static void guardarCSV(List<Resultado> resultados, Path archivo) {
        StringBuilder sb = new StringBuilder("url_imagen,archivo_local,estado,tamano_bytes\n");
        for (Resultado r : resultados) {
            sb.append(csv(r.url())).append(',')
                    .append(csv(r.archivo())).append(',')
                    .append(csv(r.estado())).append(',')
                    .append(r.bytes()).append('\n');
        }
        try {
            Files.writeString(archivo, sb.toString(), StandardCharsets.UTF_8);
            System.out.println("Reporte CSV: " + archivo.toAbsolutePath());
        } catch (IOException e) {
            System.err.println("No se pudo escribir el CSV: " + e.getMessage());
        }
    }

    private static String csv(String valor) {
        return "\"" + valor.replace("\"", "\"\"") + "\"";
    }
}
