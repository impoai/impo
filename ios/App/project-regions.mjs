import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const [project, ...regions] = process.argv.slice(2);
const path = join(project, 'project.pbxproj');
const source = readFileSync(path, 'utf8');
const knownRegions = /^(\t+)knownRegions = \([\s\S]*?^\1\);/m;
if (!knownRegions.test(source)) throw new Error(`Missing knownRegions in ${path}`);
const updated = source.replace(knownRegions, (_, indent) => {
  const rows = ['Base', ...regions].map((region) => {
    const value = region.includes('-') ? JSON.stringify(region) : region;
    return `${indent}\t${value},`;
  });
  return [`${indent}knownRegions = (`, ...rows, `${indent});`].join('\n');
});
if (source !== updated) writeFileSync(path, updated);
