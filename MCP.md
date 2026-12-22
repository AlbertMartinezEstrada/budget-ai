# Consultar Budget AI desde Claude Desktop (MCP)

El backend es también un servidor MCP: un asistente de fuera, como Claude Desktop,
puede preguntar por tus gastos y buscar en tus documentos. **Solo lee**: ninguna
herramienta cambia nada.

| Herramienta | Qué devuelve |
|---|---|
| `gasto_por_categoria` | El total de un mes y el importe de cada categoría |
| `ultimos_movimientos` | Los últimos movimientos guardados, hasta 20 |
| `buscar_en_documentos` | Los trozos de los PDF subidos que más se parecen a un texto (necesita `GEMINI_API_KEY`) |

Lo que devuelven las herramientas lo lee el asistente que las llama: con Claude
Desktop, esos datos van a Anthropic.

## 1. El token

El servidor MCP tiene su propio token, distinto de la contraseña de la aplicación.
Sin él, `/mcp` no deja entrar a nadie. Genera uno:

```bash
node -e "console.log(require('crypto').randomBytes(32).toString('base64url'))"
```

Ponlo en el `.env` como `MCP_TOKEN` (mínimo 32 caracteres) y reinicia el backend:

```bash
docker compose up -d backend
```

## 2. Probarlo

```bash
npx @modelcontextprotocol/inspector --cli http://localhost:8000/mcp --transport http \
  --method tools/list --header "Authorization: Bearer EL_TOKEN"
```

Tienen que salir las tres herramientas. Un 401 quiere decir que el token no
coincide o que el backend no lo tiene.

## 3. Claude Desktop

En *Settings → Developer → Edit Config*, en `claude_desktop_config.json`:

```json
{
  "mcpServers": {
    "budget-ai": {
      "command": "npx",
      "args": ["-y", "mcp-remote", "http://localhost:8000/mcp", "--header", "Authorization:${BUDGET_AI_AUTH}"],
      "env": { "BUDGET_AI_AUTH": "Bearer EL_TOKEN" }
    }
  }
}
```

La cabecera va en una variable porque en Windows Claude Desktop parte los
argumentos que tienen espacios. Reinicia Claude Desktop y pregunta: «¿en qué gasté
más en septiembre?».

## Seguridad

- **El token da acceso a todos tus movimientos.** No lo subas al repositorio ni lo
  pegues en un chat. Para cambiarlo, pon otro en el `.env` y reinicia.
- **No sirve para nada más**: ni para entrar en la aplicación ni para el resto de
  la API. Y al revés: la sesión del navegador no abre `/mcp`.
- **En el servidor (`docker-compose.prod.yml`) no sale a internet**: Caddy responde
  404. Está pensado para usarlo en el ordenador donde corre la aplicación.
- En casa, el puerto 8000 está abierto a tu red local: otro aparato de la red puede
  llegar a `/mcp`, pero sin el token no entra.
