import org.gradle.api.GradleException

// Run with Gradle's lib/* classpath via groovy.ui.GroovyMain, from the repo
// root, inside the required verified memory cgroup. Uses synthetic values only.
def script = new File('.fork/gradle/telegram-api.gradle').text
def temporaryRoot = java.nio.file.Files.createTempDirectory('unigram-api-test-').toFile()
def localFile = new File(temporaryRoot, 'local.properties')
def validEnvironment = [TELEGRAM_APP_ID: '12345678', TELEGRAM_APP_HASH: 'a' * 32]
def validLocal = [TELEGRAM_APP_ID: '23456789', TELEGRAM_APP_HASH: 'b' * 32]
int passed = 0

def check = { Map environment, Map local, Map expected, String errorPrefix = null ->
    if (local == null) {
        localFile.delete()
    } else {
        def properties = new Properties()
        properties.putAll(local)
        localFile.withOutputStream { properties.store(it, null) }
    }
    def fields = [:]
    def binding = new Binding([
        providers: [environmentVariable: { name -> [orNull: environment[name]] }],
        rootProject: [file: { name -> new File(temporaryRoot, name) }],
        android: { Closure configure -> configure() },
        defaultConfig: { Closure configure -> configure() },
        buildConfigField: { type, name, value -> fields[name] = [type, value] },
    ])
    try {
        new GroovyShell(this.class.classLoader, binding).evaluate(
            'import org.gradle.api.GradleException\n' + script)
        assert errorPrefix == null : 'Expected configuration failure'
        assert fields == [APP_ID: ['int', expected.TELEGRAM_APP_ID.trim()],
                          APP_HASH: ['String', '"' + expected.TELEGRAM_APP_HASH.trim() + '"']]
    } catch (GradleException error) {
        assert errorPrefix != null : 'Unexpected configuration failure'
        assert error.message.startsWith(errorPrefix)
        assert fields.isEmpty() : 'Failure must not generate partial credentials'
        // Error diagnostics must never echo supplied credentials.
        (environment.values() + (local?.values() ?: [])).findAll { it?.trim()?.size() >= 8 }.each {
            assert !error.message.contains(it.trim()) : 'Credential leaked into diagnostic'
        }
    }
    passed++
}

try {
    check(validEnvironment, null, validEnvironment)
    check([:], validLocal, validLocal)
    check(validEnvironment, validLocal, validEnvironment)
    def trimmed = [TELEGRAM_APP_ID: ' 2147483647 ', TELEGRAM_APP_HASH: ' C' + ('D' * 31) + ' ']
    check(trimmed, null, trimmed)
    check([:], null, null, 'Set both')
    check([:], [sdk: '/irrelevant'], null, 'Set both')
    check([:], [TELEGRAM_APP_ID: '23456789'], null, 'Set both')
    check([TELEGRAM_APP_ID: '12345678'], validLocal, null, 'Set both')
    check([TELEGRAM_APP_HASH: 'a' * 32], validLocal, null, 'Set both')
    check([TELEGRAM_APP_ID: '', TELEGRAM_APP_HASH: 'a' * 32], validLocal, null, 'Set both')
    ['0', '-1', '012345678', '2147483648', '9' * 30, '12345678;bad'].each { invalidId ->
        check(validEnvironment + [TELEGRAM_APP_ID: invalidId], null, null,
              'TELEGRAM_APP_ID must')
    }
    ['a' * 31, 'a' * 33, 'g' * 32, '";secret-injection-marker'].each { invalidHash ->
        check(validEnvironment + [TELEGRAM_APP_HASH: invalidHash], null, null,
              'TELEGRAM_APP_HASH must')
    }
    check([:], validLocal + [TELEGRAM_APP_HASH: 'bad-local-secret'], null,
          'TELEGRAM_APP_HASH must')
    println "Telegram API credential checks passed: ${passed}"
} finally {
    temporaryRoot.deleteDir()
}
