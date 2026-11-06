#!/usr/bin/env python3
"""Offline donor-port checks. Compilation and device UI are separate gates."""
import hashlib
import json
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / 'TMessagesProj/src/main/java'
Unigram = JAVA / 'org/unigram/android/translation'

class DonorTranslationTests(unittest.TestCase):
    def test_source_provenance_and_immutable_dependency(self):
        manifest = json.loads((ROOT / '.fork/donor-translation.json').read_text())
        self.assertRegex(manifest['revision'], r'^[0-9a-f]{40}$')
        for entry in manifest['files']:
            self.assertTrue((ROOT / entry['destination']).is_file(), entry['destination'])
            self.assertRegex(entry['sha256'], r'^[0-9a-f]{64}$')
        build = (ROOT / '.fork/gradle/translation.gradle').read_text()
        self.assertIn('extractUnigramTranslator', build)
        self.assertIn('MessageDigest', build)
        self.assertIn('translator:1.6.1@aar', build)
        self.assertTrue((ROOT / '.fork/translation/COPYING').is_file())

    def test_donor_provider_order_and_localized_settings(self):
        settings = (JAVA / 'org/unigram/android/settings/UnigramTranslationSettingsActivity.java').read_text()
        providers = re.findall(r'new ProviderInfo\(Translator\.(\w+),', settings)
        self.assertEqual(providers, ['providerGoogle', 'providerYandex', 'providerLingo',
            'providerMicrosoft', 'providerRealMicrosoft', 'providerDeepL',
            'providerTelegram', 'providerTranSmart', 'providerLLMTranslator'])
        self.assertNotIn('RadioTextCell', settings)
        self.assertNotIn('standing-scope', settings)
        resources = list((ROOT / 'TMessagesProj/src/main/res').glob('values*/unigram_translation.xml'))
        self.assertEqual(15, len(resources))
        for path in resources:
            names = [el.get('name') for el in ET.parse(path).getroot()]
            self.assertEqual(len(names), len(set(names)), str(path))
            self.assertIn('TranslatorSettings', names)

    def test_lifecycle_and_original_content_guards(self):
        donor = (Unigram / 'UnigramDonorTranslator.kt').read_text()
        for value in ['currentAccount', 'currentDialog', 'ensureActive', 'cancelAccount', 'cancelDialog']:
            self.assertIn(value, donor)
        self.assertIn('preservePoll', (Unigram / 'UnigramTranslationMessages.java').read_text())
        for file, value in [('UnigramInputTranslation.java', 'TextUtils.equals(draft, field.getText())'), ('UnigramArticleTranslation.kt', 'cancel'),
                            ('UnigramRichTranslation.kt', 'NativeByteBuffer')]:
            self.assertIn(value, (Unigram / file).read_text())
        models = (Unigram / 'donor/llm/net/OpenAICompatClient.java').read_text()
        self.assertIn('optionalParametersDisabledModels', models)
        self.assertNotIn('FileLog.d(', models)
        self.assertNotIn('FileLog.e(', models)
        self.assertIn('UnigramSecretStore', (Unigram / 'donor/config/ConfigItem.java').read_text())

    def test_all_translation_surfaces_are_registered(self):
        hooks = (ROOT / '.fork/hooks.yml').read_text()
        for path in ['messenger/MessageObject.java', 'messenger/RichMessageLayout.java',
                     'messenger/TranslateController.java', 'tgnet/TLRPC.java',
                     'ui/ArticleViewer.java', 'ui/ChatActivity.java', 'ui/Cells/ChatMessageCell.java',
                     'ui/Components/ChatActivityEnterView.java', 'ui/Components/EditTextCaption.java',
                     'ui/Components/TranslateAlert2.java', 'ui/web/WebActionBar.java']:
            self.assertIn('TMessagesProj/src/main/java/org/telegram/' + path, hooks)
        feature = (ROOT / '.fork/features/translation-providers.yml').read_text()
        for path in Unigram.rglob('*'):
            if path.is_file():
                self.assertIn(path.relative_to(ROOT).as_posix(), feature)
        self.assertIn('unigram_translate_selected', (JAVA / 'org/telegram/ui/ChatActivity.java').read_text())

if __name__ == '__main__':
    unittest.main()
