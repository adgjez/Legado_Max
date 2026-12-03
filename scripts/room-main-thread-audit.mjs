#!/usr/bin/env node
/**
 * Room 主线程查询审计（allowMainThreadQueries 清理用）
 *
 * 用法：node scripts/room-main-thread-audit.mjs [--top N]
 *
 * 逻辑：扫描 app/src/main/java/io/legado/app/{ui,help,model,service} 里对 appDb.*Dao 的调用，
 * 用"向前找最近的 fun 起点"粗略归属函数，并按"所在 package 是否 ui/"标记高风险，
 * 输出按文件聚合的清单，供人工确认哪些调用发生在主线程。
 *
 * 说明：静态启发式，不做数据流分析；suspend/withContext 的判定只用于降噪，最终以 StrictMode 运行日志为准。
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';

const ROOT = process.cwd();
const SRC = join(ROOT, 'app/src/main/java/io/legado/app');
const DIRS = ['ui', 'help', 'model', 'service'];
const daoCall = /appDb\.([A-Za-z0-9_]+Dao)\.[A-Za-z0-9_]+/;
const funLine = /^\s*(?:private |internal |public |protected |override |suspend |inline |operator )*fun\s/;

const rows = [];

function walk(dir) {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    const st = statSync(p);
    if (st.isDirectory()) walk(p);
    else if (p.endsWith('.kt')) scanFile(p);
  }
}

function scanFile(path) {
  const lines = readFileSync(path, 'utf8').split('\n');
  for (let i = 0; i < lines.length; i++) {
    const m = lines[i].match(daoCall);
    if (!m) continue;
    // 向前找最近函数定义与是否 suspend / 是否在 withContext(IO) 附近
    let fnLine = '';
    let fnSuspend = false;
    for (let j = i; j >= Math.max(0, i - 400); j--) {
      if (funLine.test(lines[j])) {
        fnLine = lines[j].trim();
        fnSuspend = /\bsuspend\b/.test(lines[j]);
        break;
      }
    }
    rows.push({
      file: relative(ROOT, path).replaceAll('\\', '/'),
      line: i + 1,
      dao: m[1],
      fn: fnLine.replace(/\s*\{?\s*$/, '').slice(0, 120),
      suspendFn: fnSuspend,
    });
  }
}

for (const d of DIRS) walk(join(SRC, d));

const byFile = new Map();
for (const r of rows) {
  const key = r.file;
  if (!byFile.has(key)) byFile.set(key, []);
  byFile.get(key).push(r);
}

const sorted = [...byFile.entries()].sort((a, b) => b[1].length - a[1].length);
console.log('Room DAO 调用点（ui/help/model/service）总计:', rows.length);
console.log('涉及文件:', sorted.length);
console.log('其中 ui/ 下（主线程风险最高）:', rows.filter(r => r.file.startsWith('app/src/main/java/io/legado/app/ui/')).length);
console.log('');
for (const [file, list] of sorted.slice(0, 30)) {
  console.log(String(list.length).padStart(4), file);
  for (const r of list.slice(0, 3)) {
    console.log('     ', 'L' + r.line, r.dao, '|', r.suspendFn ? 'suspend' : 'non-suspend', '|', r.fn);
  }
  if (list.length > 3) console.log('      ...');
}
