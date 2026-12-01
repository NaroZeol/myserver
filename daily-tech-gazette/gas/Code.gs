const HISTORY_NAME = 'DailyGazette_History.txt';
const SUBJECT = /^\[DailyGazette\] (\d{4}-\d{2}-\d{2})$/;

function parseIssue(raw, date, generatedAt = new Date().toISOString()) {
  const text = raw.replace(/\r\n?/g, '\n');
  const blocks = text.split(/^[\t ]*===ARTICLE===[\t ]*$/m).slice(1);
  const articles = [];
  const defaultTitle = '每日技术广度报刊 ' + date;

  for (const block of blocks) {
    let remainder = block.trim();
    const fields = {};
    while (true) {
      const header = /^(CATEGORY|TITLE|TLDR):[\t ]*([^\n]*)(?:\n|$)/.exec(remainder);
      if (!header) break;
      fields[header[1]] = header[2].trim();
      remainder = remainder.slice(header[0].length).trimStart();
    }
    const separator = /^---[\t ]*(?:\n|$)/.exec(remainder);
    if (!separator && !Object.keys(fields).length) continue;
    const markdown = (separator ? remainder.slice(separator[0].length) : remainder).trim();
    if (!markdown) continue;
    const number = articles.length + 1;
    articles.push({
      id: date + '-' + number,
      category: fields.CATEGORY || '综合',
      title: fields.TITLE || defaultTitle + (number === 1 ? '' : ' · ' + number),
      tldr: fields.TLDR || '',
      markdown
    });
  }

  const parseMode = articles.length ? 'structured' : 'fallback_raw';
  if (!articles.length) {
    articles.push({ id: date + '-1', category: '综合', title: defaultTitle, tldr: '', markdown: raw });
  }
  return {
    date,
    issue_id: date,
    generated_at: generatedAt,
    estimated_minutes: Math.max(5, Math.round(text.length / 260)),
    parse_mode: parseMode,
    articles
  };
}

function mergeIndex(index, issue, updatedAt = new Date().toISOString()) {
  const existing = index ? index.issues : [];
  const entries = new Map(existing.map(entry => [entry.date, entry]));
  entries.set(issue.date, {
    date: issue.date,
    estimated_minutes: issue.estimated_minutes,
    titles: issue.articles.map(article => article.title)
  });
  const issues = Array.from(entries.values())
    .sort((left, right) => right.date.localeCompare(left.date)).slice(0, 365);
  if (index && index.total === issues.length && JSON.stringify(existing) === JSON.stringify(issues)) return index;
  return { updated_at: updatedAt, total: issues.length, issues };
}

function requiredProperty(properties, name) {
  const value = (properties.getProperty(name) || '').trim();
  if (!value) throw new Error('Missing Script Property: ' + name);
  return value;
}

function githubRequest(config, path, method, payload) {
  const options = {
    method,
    headers: {
      Authorization: 'Bearer ' + config.token,
      Accept: 'application/vnd.github+json',
      'X-GitHub-Api-Version': '2022-11-28'
    },
    muteHttpExceptions: true
  };
  if (payload) {
    options.contentType = 'application/json';
    options.payload = JSON.stringify(payload);
  }
  const response = UrlFetchApp.fetch(config.base + 'public/' + path, options);
  const code = response.getResponseCode();
  if (method === 'get' && code === 404) return null;
  if (code < 200 || code >= 300) throw new Error('GitHub ' + method + ' ' + path + ': ' + code);
  return JSON.parse(response.getContentText());
}

function updateGithubFile(config, path, update) {
  const file = githubRequest(config, path, 'get');
  const current = file ? JSON.parse(Utilities.newBlob(Utilities.base64Decode(file.content))
    .getDataAsString('UTF-8')) : null;
  const next = update(current);
  if (next === current) return next;
  const payload = {
    message: 'Update Gazette ' + path,
    content: Utilities.base64Encode(JSON.stringify(next, null, 2) + '\n', Utilities.Charset.UTF_8)
  };
  if (file) payload.sha = file.sha;
  githubRequest(config, path, 'put', payload);
  return next;
}

function historyFile() {
  const files = DriveApp.getRootFolder().getFilesByName(HISTORY_NAME);
  return files.hasNext() ? files.next() : null;
}

function rememberIssue(issue) {
  const file = historyFile();
  const previous = file ? file.getBlob().getDataAsString('UTF-8') : '';
  const entries = new Set(previous.split(/\r?\n/).filter(Boolean));
  for (const article of issue.articles) entries.add(issue.date + ' | ' + article.title.replace(/[\r\n]+/g, ' '));
  // Retain the last 240 titles by issue date even when older mail arrives late.
  const text = Array.from(entries).sort((a, b) => a.slice(0, 10).localeCompare(b.slice(0, 10)))
    .slice(-240).join('\n') + '\n';
  if (file && text !== previous) file.setContent(text);
  if (!file) DriveApp.createFile(HISTORY_NAME, text, MimeType.PLAIN_TEXT);
}

function publishIssue(config, issue) {
  const path = 'issues/' + issue.date + '.json';
  const published = updateGithubFile(config, path, current => current || issue);
  updateGithubFile(config, 'index.json', index => mergeIndex(index, published));
  updateGithubFile(config, 'latest.json', latest => {
    // The seed latest.json is a sample and has no corresponding archive.
    if (latest && latest.date >= published.date) {
      if (latest.date === published.date && JSON.stringify(latest) === JSON.stringify(published)) return latest;
      if (latest.date > published.date && githubRequest(config, 'issues/' + latest.date + '.json', 'get')) return latest;
    }
    return published;
  });
  rememberIssue(published);
}

function unreadIssues(sender) {
  const messages = [];
  const query = 'subject:"[DailyGazette]" is:unread';
  for (let offset = 0; ; offset += 50) {
    const threads = GmailApp.search(query, offset, 50);
    for (const thread of threads) {
      for (const message of thread.getMessages()) {
        if (!message.isUnread()) continue;
        const from = /<([^<>]+)>\s*$/.exec(message.getFrom());
        if ((from ? from[1] : message.getFrom()).trim().toLowerCase() !== sender) continue;
        const match = SUBJECT.exec(message.getSubject());
        if (!match) continue;
        const date = new Date(match[1] + 'T00:00:00Z');
        if (!Number.isNaN(date.getTime()) && date.toISOString().slice(0, 10) === match[1] && match[1].slice(0, 4) !== '0000') {
          messages.push({ date: match[1], received: message.getDate(), message });
        }
      }
    }
    if (threads.length < 50) break;
  }
  return messages.sort((a, b) => a.date.localeCompare(b.date) || a.received - b.received);
}

function syncGazette() {
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(1000)) return;
  try {
    const properties = PropertiesService.getScriptProperties();
    const owner = requiredProperty(properties, 'REPO_OWNER');
    const repo = requiredProperty(properties, 'REPO_NAME');
    const config = {
      token: requiredProperty(properties, 'GITHUB_TOKEN'),
      base: 'https://api.github.com/repos/' + encodeURIComponent(owner) + '/' + encodeURIComponent(repo) + '/contents/'
    };
    const sender = (properties.getProperty('GAZETTE_SENDER') || Session.getEffectiveUser().getEmail()).trim().toLowerCase();
    if (!sender) throw new Error('Missing Gazette sender address');
    for (const item of unreadIssues(sender)) {
      publishIssue(config, parseIssue(item.message.getPlainBody(), item.date, item.received.toISOString()));
      item.message.markRead();
    }
  } finally {
    lock.releaseLock();
  }
}

function checkDailyHealth() {
  const lock = LockService.getScriptLock();
  lock.waitLock(30000);
  try {
    const properties = PropertiesService.getScriptProperties();
    const date = Utilities.formatDate(new Date(), Session.getScriptTimeZone(), 'yyyy-MM-dd');
    if (properties.getProperty('LAST_GAZETTE_ALERT_DATE') === date) return;
    const file = historyFile();
    const text = file ? file.getBlob().getDataAsString('UTF-8') : '';
    if (text.split(/\r?\n/).some(line => line.startsWith(date + ' | '))) return;
    GmailApp.sendEmail(requiredProperty(properties, 'ALERT_EMAIL'),
      '[Gazette Alert] ' + date + ' 报刊未生成',
      '今天的报刊尚未同步到 DailyGazette_History.txt。请检查 Gemini Tasks、Gmail 和 Apps Script 的执行记录。');
    properties.setProperty('LAST_GAZETTE_ALERT_DATE', date);
  } finally {
    lock.releaseLock();
  }
}

if (typeof module !== 'undefined') module.exports = { parseIssue, mergeIndex };
