package dev.stratus.core.i18n

/**
 * Spanish. Sorted as the English sorts, so a sentence is found where it
 * would be looked for; the web UI's wording where it says the same thing
 * (`internal/web/i18n/es.json` in stratus-backend).
 */
internal val Spanish: Map<String, String> = mapOf(
    " or " to " o ",
    "\"{0}\" is not a port number." to "«{0}» no es un número de puerto.",
    "\"{0}\" is not an address." to "«{0}» no es una dirección.",
    "A username cannot contain a colon." to "Un nombre de usuario no puede contener dos puntos.",
    "About Stratus" to "Acerca de Stratus",
    "Cancel" to "Cancelar",
    "Cancelled. Nothing was sent to {0}." to "Cancelado. No se ha enviado nada a {0}.",
    "Could not reach {0}. Check the address, and that this device is on the same network." to
        "No se pudo conectar con {0}. Comprueba la dirección y que este dispositivo está en la misma red.",
    "Edit server" to "Editar servidor",
    "Hide" to "Ocultar",
    "It matches" to "Coincide",
    "Nothing is published at {0} on {1}. Type the full path to your files." to
        "No hay nada publicado en {0} en {1}. Escribe la ruta completa a tus archivos.",
    "Nothing vouches for this certificate" to "Nadie avala este certificado",
    "Password" to "Contraseña",
    "Put the username and password in their own fields, not in the address." to
        "Pon el usuario y la contraseña en sus propios campos, no en la dirección.",
    "Save" to "Guardar",
    "Send anyway" to "Enviar igualmente",
    "Server address" to "Dirección del servidor",
    "Show" to "Mostrar",
    "Sign in" to "Iniciar sesión",
    "Sign in to your server" to "Inicia sesión en tu servidor",
    "Stratus backs up to a WebDAV server you run: a Stratus server, Nextcloud or any other. Type its address, user name and password." to
        "Stratus hace la copia de seguridad en un servidor WebDAV que tú gestionas: un servidor Stratus, Nextcloud o cualquier otro. Escribe su dirección, usuario y contraseña.",
    "That looks like a link to a page. Use the address of the server itself." to
        "Eso parece un enlace a una página. Usa la dirección del propio servidor.",
    "The demo is open to anyone and emptied every hour. Do not back up anything of yours to it." to
        "La demo está abierta a cualquiera y se vacía cada hora. No guardes en ella nada tuyo.",
    "This connection is not encrypted" to "Esta conexión no está cifrada",
    "Try the demo" to "Probar la demo",
    "Type the address of your server." to "Escribe la dirección de tu servidor.",
    "Username" to "Usuario",
    "You asked for an http address." to "Has pedido una dirección http.",
    "{0} answered, but there is no WebDAV at {1}. A server's WebDAV address is often not the one its web interface shows -- type the full path it documents." to
        "{0} ha respondido, pero no hay WebDAV en {1}. La dirección WebDAV de un servidor no suele ser la que muestra su interfaz web: escribe la ruta completa que indique su documentación.",
    "{0} did not accept that username and password." to "{0} no ha aceptado ese usuario y contraseña.",
    "{0} does not answer over https." to "{0} no responde por https.",
    "{0} is not an address this app can open." to "{0} no es una dirección que esta app pueda abrir.",
    "{0} presented a certificate no authority on this device vouches for, which is normal for a server you run yourself and is also what somebody intercepting the connection would look like.\n\nAccept it only if this matches what your server prints:\n\n{1}" to
        "{0} ha presentado un certificado que ninguna autoridad de este dispositivo avala, lo normal en un servidor que gestionas tú y también lo que se vería si alguien interceptara la conexión.\n\nAcéptalo solo si esto coincide con lo que muestra tu servidor:\n\n{1}",
    "{0} Your password would be sent in clear text, readable by anyone between this phone and the server. On your own network that may be fine. You will only be asked this once for {1}." to
        "{0} Tu contraseña se enviaría en claro, legible para cualquiera entre este teléfono y el servidor. En tu propia red puede no importar. Solo se te preguntará una vez para {1}.",
)
