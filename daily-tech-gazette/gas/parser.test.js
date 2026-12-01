const assert = require('node:assert/strict');
const test = require('node:test');
const { parseIssue, mergeIndex } = require('./Code.gs');

const sample = `===ARTICLE===
CATEGORY: 基石深潜
TITLE: 为什么现代数据库越来越偏爱 io_uring？
TLDR: 通过内核与用户态共享环形缓冲区，消除传统异步 IO 频繁的系统调用与上下文切换开销。
---
### 核心痛点
在高并发 NVMe SSD 场景下，传统 POSIX AIO 存在阻塞风险，而 epoll 对本地磁盘文件基本无效。每次读写都触发系统调用（syscall）和内核态切换，CPU 很快就会被软中断和上下文切换打满，无法吃满现代存储硬件的 IOPS。

### 关键机制
Linux 5.1 引入的 io_uring 在用户空间和内核空间之间开辟了两块共享内存环形队列：提交队列（SQ）和完成队列（CQ）。应用程序只需把 IO 请求批量写入 SQ，内核线程即可异步消费并把结果写入 CQ，全程几乎不需要额外的系统调用（甚至可开启 SQPOLL 模式实现零 syscall 提交）。

### 现状与局限
RocksDB、ScyllaDB 等现代存储引擎已逐步接入 io_uring。但它的局限在于对 Linux 内核版本要求较高（生产环境通常建议 5.10 以上），且由于直接暴露底层环形队列，早期内核曾多次爆出安全漏洞，部分云厂商默认在容器内禁用该特性。

===ARTICLE===
CATEGORY: 跨界奇点
TITLE: 航空飞控的三余度投票机制：物理世界如何解决拜占庭容错？
TLDR: 现代客机通过异构硬件与独立开发的软件，在毫秒级内以多数表决隔离硬件与逻辑故障。
---
### 核心痛点
飞行控制计算机一旦发生单点故障或软件死锁，后果是灾难性的。单纯增加三台一模一样的计算机做热备（同构冗余），虽然能防硬件损坏，却防不住软件本身的逻辑 Bug——三台机器会在同一微秒触发同一个除零异常。

### 关键机制
空客等现代电传飞控系统采用“异构多通道 + 多数表决（Voting）”架构。不仅使用不同架构的处理器芯片，甚至交由完全独立的开发团队、使用不同的编程语言与编译器实现同一套控制律。飞行过程中，指令通道与监控通道并行计算，表决器在毫秒级比对输出偏差；一旦某通道持续偏离阈值，即被物理切断，由其余通道无缝接管。

### 现状与局限
这种极致可靠性的代价是开发与适航认证成本呈指数级上升，且需求文档本身的歧义仍可能导致独立团队犯下相同的理解错误（共因失效）。在软件工程中，它启发了金融核心清算系统与高安全网关的“异构双活核对”设计。`;

const date = '2026-11-22';
const timestamp = '2026-11-22T08:05:00.000Z';

test('标准四篇 · 保留栏目顺序、标题和 Markdown', () => {
  const next = [
    '===ARTICLE===\nCATEGORY: 硬核前沿\nTITLE: 用可验证延迟函数产生公开随机数\nTLDR: 计算需要顺序执行，验证可快速完成。\n---\n### 关键机制\n比较计算与验证的成本。',
    '===ARTICLE===\nCATEGORY: 工程视野\nTITLE: 事务发件箱的重复投递边界\nTLDR: 同一事务提交业务状态和待投递记录。\n---\n### 关键机制\n消费者保留稳定的去重键。'
  ];
  const boundary = sample.indexOf('===ARTICLE===', 1);
  const body = [sample.slice(0, boundary).trimEnd(), ...next, sample.slice(boundary)].join('\n\n');
  const issue = parseIssue(body.replace(/\n/g, '\r\n'), date, timestamp);
  assert.equal(issue.parse_mode, 'structured');
  assert.equal(issue.issue_id, date);
  assert.equal(issue.generated_at, timestamp);
  assert.equal(issue.estimated_minutes, Math.max(5, Math.round(body.length / 260)));
  assert.deepEqual(issue.articles.map(article => article.category), ['基石深潜', '硬核前沿', '工程视野', '跨界奇点']);
  assert.deepEqual(issue.articles.map(article => article.id), [1, 2, 3, 4].map(i => date + '-' + i));
  assert.equal(issue.articles[0].title, '为什么现代数据库越来越偏爱 io_uring？');
  assert.match(issue.articles[3].markdown, /^### 核心痛点\n/);
  assert.equal(issue.articles[2].tldr, '同一事务提交业务状态和待投递记录。');
  assert.equal(parseIssue(sample, date, timestamp).articles.length, 2);
});

test('缺字段 · 保留正文并为类别、标题和摘要填默认值', () => {
  const body = '===ARTICLE===\nTITLE: 保留原题\n---\n第一篇\n---\n正文分隔线\n===ARTICLE===\n---\n第二篇';
  const issue = parseIssue(body, date, timestamp);
  assert.equal(issue.parse_mode, 'structured');
  assert.deepEqual(issue.articles, [
    { id: date + '-1', category: '综合', title: '保留原题', tldr: '', markdown: '第一篇\n---\n正文分隔线' },
    { id: date + '-2', category: '综合', title: '每日技术广度报刊 ' + date + ' · 2', tldr: '', markdown: '第二篇' }
  ]);
});

test('无有效分隔块 · fallback_raw 完整保留邮件原文', () => {
  for (const body of ['  ### 额外邮件原文\r\n保留换行与空行\r\n\r\n', '说明\n===ARTICLE===\nTITLE: 没有正文']) {
    assert.deepEqual(parseIssue(body, date, timestamp), {
      date, issue_id: date, generated_at: timestamp, estimated_minutes: 5, parse_mode: 'fallback_raw',
      articles: [{ id: date + '-1', category: '综合', title: '每日技术广度报刊 ' + date, tldr: '', markdown: body }]
    });
  }
});

test('历史索引 · 同日更新幂等，倒序，仅保留最近 365 期', () => {
  const previous = { date: '2026-11-21', estimated_minutes: 10, titles: ['上期'] };
  const duplicate = { date, estimated_minutes: 7, titles: ['旧标题'] };
  const issue = parseIssue(sample, date, timestamp);
  const merged = mergeIndex({ issues: [previous, duplicate, duplicate] }, issue, timestamp);
  assert.equal(merged.total, 2);
  assert.deepEqual(merged.issues, [
    { date, estimated_minutes: issue.estimated_minutes, titles: issue.articles.map(article => article.title) },
    previous
  ]);
  assert.deepEqual(mergeIndex(merged, issue, '2026-11-23T00:00:00Z'), merged);
  const year = Array.from({ length: 365 }, (_, i) => ({
    date: new Date(Date.UTC(2024, 0, 1 + i)).toISOString().slice(0, 10), estimated_minutes: 5, titles: ['样本']
  }));
  const capped = mergeIndex({ issues: year }, issue, timestamp);
  assert.equal(capped.total, 365);
  assert.equal(capped.issues[0].date, date);
  assert.equal(capped.issues.at(-1).date, '2024-01-02');
});
