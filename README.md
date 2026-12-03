# ImageDownloader

Aplicación Java de línea de comandos que descarga las imágenes (`<img>`) de una página web.
Usa **solo la API estándar de Java**: `URL`, `URLConnection`, `HttpURLConnection`, `Files`, `Path`, `Pattern`.

## Requisitos
- JDK 17 o superior
- Git (opcional)

## Decisiones de diseño
- Redirecciones seguidas manualmente (máx. 5), validando que el destino sea http/https.
- Tiempos máximos: 10 s de conexión y 15 s de lectura.
- Límite de 10 MB por imagen (se revisa `Content-Length` y los bytes realmente leídos).
- El tipo de archivo se decide por el tipo MIME (`image/png`, `image/jpeg`, `image/gif`, `image/webp`), no por la URL.
- Nunca sobrescribe: si el nombre existe, agrega sufijo (`imagen_001_1.png`).
- Si falla una descarga se borra el archivo parcial y se continúa con la siguiente.

## Limitaciones
- Se usan expresiones regulares, no un parser HTML: no soporta atributos sin comillas,
  `srcset`, `<picture>`, imágenes cargadas con JavaScript ni CSS `background-image`.
- Formatos SVG/BMP/ICO no se guardan (se pueden agregar al `Map EXTENSIONES`).

## Pruebas funcionales
| Caso | Resultado | Evidencia |
|---|---|---|
| P01 Sin argumentos | OK | (pega captura/salida) |
| P02 ... P12 | | |

## Respuestas de reflexión
