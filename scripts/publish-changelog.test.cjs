const assert = require('node:assert/strict')
const test = require('node:test')
const { renderChangelog, releaseNotes, seriesFor } = require('./publish-changelog.cjs')

test('renders each release from its own previous tag, newest first', () => {
  const ranges = []
  const result = renderChangelog('Mobile', ['mobile-v1.3.0', 'android-v2.0.0'], range => {
    ranges.push(range)
    return [`change for ${range}`]
  })
  assert.deepEqual(ranges, ['mobile-v1.3.0', 'mobile-v1.3.0..android-v2.0.0'])
  assert.ok(result.indexOf('## android-v2.0.0') < result.indexOf('## mobile-v1.3.0'))
  assert.match(result, /Changes since mobile-v1\.3\.0\./)
})

test('replaces only the old generated commit list and keeps curated notes', () => {
  const generated = '> [!WARNING]\nBeta release.\n\n## What\'s Changed\n\nChanges since mobile-v1.2.0:\n\n- feat(ui): example (abcdef0)'
  const mobile = releaseNotes(generated, 'android-v2.0.0', 'mobile-v1.2.0')
  assert.ok(!mobile.includes('- feat(ui)'))
  assert.match(mobile, /Beta release\./)
  assert.match(mobile, /## What's Changed\n\nChanges since mobile-v1\.2\.0:\n\nFull changelog: \[mobile\/CHANGELOG\.md\]\(https:\/\/github\.com\/AMWolfstein\/Sistrum\/blob\/main\/mobile\/CHANGELOG\.md\)/)
  const curated = releaseNotes('# Sistrum Mobile — What\'s New\n\nChanges since mobile-v1.2.1.\n\n- Better lyrics.', 'android-v2.0.0', 'mobile-v1.2.1')
  assert.match(curated, /- Better lyrics\./)
  assert.match(curated, /## What's Changed\n\nChanges since mobile-v1\.2\.1:/)
  assert.match(curated, /\[mobile\/CHANGELOG\.md\]/)
  assert.equal(releaseNotes(curated, 'android-v2.0.0', 'mobile-v1.2.1'), curated)
  assert.equal(
    releaseNotes('## What\'s Changed\n\nAll commits:\n\nNo major changes (features or fixes) in this release.', 'mobile-v1.0.0', 'mobile-v0.1.14'),
    "## What's Changed\n\nChanges since mobile-v0.1.14:\n\nFull changelog: [mobile/CHANGELOG.md](https://github.com/AMWolfstein/Sistrum/blob/main/mobile/CHANGELOG.md)",
  )
})

test('only Android release tags have a changelog series', () => {
  assert.equal(seriesFor('android-v2.0.0').path, 'mobile/CHANGELOG.md')
  assert.equal(seriesFor('mobile-v1.3.0').path, 'mobile/CHANGELOG.md')
  assert.equal(seriesFor('ios-v1.0.0'), undefined)
  assert.equal(seriesFor('v1.3.0'), undefined)
})
