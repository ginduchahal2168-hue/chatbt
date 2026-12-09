import { ZipInputFile } from './zipExporter';

export interface AndroidProjectFile extends ZipInputFile {
  category:
    | 'Gradle & Manifest'
    | 'Transport & Mesh'
    | 'Crypto & Room DB'
    | 'Audio & Video Calls'
    | 'Compose UI & Service'
    | 'i18n & Tests';
  stage: string;
}

const rawModules = import.meta.glob('/android-app/**/*', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>;

function classifyFile(relPath: string): { category: AndroidProjectFile['category']; stage: string } {
  if (
    relPath.endsWith('.kts') ||
    relPath.endsWith('.properties') ||
    relPath.endsWith('.pro') ||
    relPath.endsWith('AndroidManifest.xml') ||
    relPath.endsWith('README_BUILD_AND_TEST.md') ||
    relPath.endsWith('gradlew') ||
    relPath.endsWith('gradlew.bat')
  ) {
    return { category: 'Gradle & Manifest', stage: 'Build & Setup' };
  }
  if (relPath.includes('/test/')) {
    return { category: 'i18n & Tests', stage: 'Unit Tests' };
  }
  if (relPath.includes('/res/values') && relPath.endsWith('strings.xml')) {
    return { category: 'i18n & Tests', stage: 'i18n (en/pa/hi/ur)' };
  }
  if (relPath.includes('/crypto/') || relPath.includes('/db/')) {
    return { category: 'Crypto & Room DB', stage: 'E2EE & Room' };
  }
  if (relPath.includes('/audio/') || relPath.includes('/video/') || relPath.includes('/call/')) {
    return { category: 'Audio & Video Calls', stage: 'Voice & Video' };
  }
  if (
    relPath.includes('/transport/') ||
    relPath.includes('/nearby/') ||
    relPath.includes('/wifidirect/') ||
    relPath.includes('/mesh/') ||
    relPath.includes('/repository/') ||
    relPath.includes('/model/')
  ) {
    return { category: 'Transport & Mesh', stage: 'P2P & Mesh' };
  }
  return { category: 'Compose UI & Service', stage: 'UI, Hilt & Service' };
}

export const ANDROID_PROJECT_FILES: AndroidProjectFile[] = Object.entries(rawModules)
  .map(([fullPath, content]) => {
    const relPath = fullPath.replace(/^\/android-app\//, '');
    const meta = classifyFile(relPath);
    return {
      path: relPath,
      content,
      category: meta.category,
      stage: meta.stage,
    };
  })
  .sort((a, b) => a.path.localeCompare(b.path));
