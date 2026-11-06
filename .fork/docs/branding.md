# Unigram branding and identity

The organization is Unigram LLC. Product modules use Unigram/unigram names:
Java packages org.unigram, C++ namespaces Unigram/unigram, native targets,
JNI entry points, build scripts, resources and feature metadata.

The installed application ID is org.unigram.messenger (with beta/web variant
suffixes), and every APK is named Unigram.apk. Application BuildConfig namespaces,
provider authorities and contact-account types use the Unigram identity. This is
a separate Android installation; Telegram's private application data is not moved.
Firebase is enabled only with a configuration registered for the Unigram package.
The bundled upstream Telegram configurations are retained as reference and unused.

Vector masters live in .fork/branding/. settings.svg is the unfilled outline
used by the settings button, without a colored tile. The tray has outline/filled
masks. The ghost mask is tinted from the current light, dark or custom theme.

The app icon picker offers three unfilled Unigram styles: Sky (Небо), Peach
(Персик) and Twilight (Сумерки), alongside all six original Telegram options.
Their launcher artwork, preview layers and English/Russian captions agree;
captions in unigram_settings.xml are included in runtime binary localization.
DefaultIcon remains the Sky unicorn so an update preserves the current icon.
Peach and Twilight have separate Unigram aliases; the original Telegram default
has its own TelegramIcon alias. The other Telegram aliases and original artwork
are preserved. Unigram's styles are available without Premium; Telegram's original
Premium preview and gating remain unchanged. On Android 6 the shared loader uses
VectorDrawableCompat for Unigram gradients and the native loader for Telegram's
bitmap/shape layers.

Legacy encryption magic, authenticated-data domains, credential identifiers,
serialized preference keys and the .nxsettings format retain their old bytes to
read existing data and synchronize with existing servers. External repositories
and pinned generator names retain their original names. These are compatibility
identifiers, not active modules. Agent guidance stays local and ignored.

The about/version block separates the product from its Telegram base: Unigram
Android, Unigram version dev, then the upstream Telegram version. No Unigram release
number exists yet. Installer/package versions and Telegram update checks retain
the upstream numeric version.

Android uses its existing Unigram language selector for the product version
label because the app filters bundled locale resources and loads Telegram
translations dynamically.
