/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#include "Config.h"
#include "ConnectionsManager.h"
#include "../unigram/profile/profile_jni.h"

Config::Config(int32_t instance, std::string fileName) {
    instanceNum = instance;
    configPath = ConnectionsManager::getInstance(instanceNum).currentConfigPath + fileName;
    backupPath = configPath + ".bak";
}

NativeByteBuffer *Config::readConfig() {
    return unigram::profile::ReadConfig(configPath, unigramUnavailable);
}

void Config::writeConfig(NativeByteBuffer *buffer) {
    unigram::profile::WriteConfig(configPath, buffer, unigramUnavailable);
}
