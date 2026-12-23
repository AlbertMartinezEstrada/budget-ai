# Preguntar al asistente desde Liferay

Un widget de otra web puede llamar a `POST /asistente` con un token propio. **Solo
abre esa ruta, y solo lee**: no sirve para entrar en la aplicación ni para el resto
de la API.

La sesión del navegador no vale para esto: su cookie es `SameSite=Strict`, y
compartirla daría acceso a todo.

## 1. El token

```bash
node -e "console.log(require('crypto').randomBytes(32).toString('base64url'))"
```

En el `.env`:

```bash
ASSISTANT_TOKEN=el_token_generado
# Solo si llama el navegador (opción B). Sin barra al final; varios, con comas
ASSISTANT_ALLOWED_ORIGINS=http://localhost:8080
```

Y `docker compose up -d backend`. Hace falta también `GEMINI_API_KEY`: sin ella el
asistente responde 503.

## 2. Probarlo

```bash
curl -X POST http://localhost:8000/asistente \
  -H "Authorization: Bearer EL_TOKEN" \
  -H "Content-Type: application/json" -H "Accept-Language: es" \
  -d '{"pregunta": "¿Cuánto gasté en total en febrero de 2026?"}'
```

```json
{"resposta": "En febrero de 2026 gastaste 246,79 €."}
```

| Código | Qué pasa |
|---|---|
| 401 | El token no coincide o el backend no lo tiene |
| 400 | Pregunta vacía o de más de 500 caracteres; el motivo va en `message` |
| 502 / 503 | Gemini no contesta / falta `GEMINI_API_KEY` |

## 3. Desde el widget

**A. Desde el servidor de Liferay (recomendado).** El widget llama a un recurso del
propio portlet y es Java quien llama a Budget AI. El token no llega nunca al
navegador y no hace falta configurar CORS:

```java
HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:8000/asistente"))
        .header("Authorization", "Bearer " + System.getenv("ASSISTANT_TOKEN"))
        .header("Content-Type", "application/json")
        .header("Accept-Language", "es")
        .timeout(Duration.ofSeconds(60))
        .POST(HttpRequest.BodyPublishers.ofString(questionAsJson))
        .build();
```

Si Liferay corre en Docker, `localhost` es su propio contenedor: usa
`http://host.docker.internal:8000`.

**B. Desde el navegador.** Más corto, pero **quien abra la página puede ver el
token**. Solo para pruebas en tu ordenador:

```js
const response = await fetch('http://localhost:8000/asistente', {
    method: 'POST',
    headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
        'Accept-Language': 'es'
    },
    body: JSON.stringify({ pregunta: question })
});
const body = await response.json();
answerElement.textContent = response.ok ? body.resposta : body.message;
```

`textContent` y no `innerHTML`: la respuesta la escribe un modelo a partir de los
textos del banco. No envíes `credentials: 'include'`: el navegador la rechazaría.

## Seguridad

- **El token deja preguntar por todos tus gastos**, y cada pregunta gasta tokens de
  Gemini. No lo subas a ningún repositorio.
- **Para una demo, usa una base de datos con datos inventados**, no la tuya.
- No pongas el origen de Liferay en `CORS_ALLOWED_ORIGINS`: ese permite las cookies
  en toda la API, y desde otro puerto de tu ordenador sí viajan.
- En el servidor (`docker-compose.prod.yml`), `/api/asistente` es público: con el
  token puesto, cualquiera que lo tenga puede preguntar. Déjalo vacío si no lo usas.
