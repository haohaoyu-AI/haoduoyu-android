"""Select Android checks from the entire PR. Never infer scope from a title or label."""
import os
import re
import subprocess

APP = 'native-app/android/app/src/'
MAIN = APP + 'main/'
JAVA = MAIN + 'java/xyz/haoduoyu/personal/'


def classify(paths):
    groups = set()
    for path in paths:
        if path == 'README.md' or (re.fullmatch(r'docs/.+\.md', path) and path != 'docs/install-preview.md'):
            continue
        if path.startswith(APP + 'test/') and path.endswith(('.java', '.kt')):
            groups.add('unit')
        elif path == JAVA + 'pwa/FileChoice.java':
            groups.add('chooser')
        elif path in {JAVA + 'live/' + name + '.java' for name in ('TodayWidget', 'WidgetTags', 'TodayList')}:
            groups.add('widget')
        elif path.startswith(MAIN + 'res/') and re.fullmatch(
                r'(?:layout/(?:today_widget|widget_task|live_(?:today|tag|notice))\w*|'
                r'drawable/(?:live_|widget_)\w+)\.xml', path[len(MAIN + 'res/'):]):
            groups.add('widget')
        elif path.startswith(MAIN + 'res/') and re.fullmatch(
                r'(?:drawable/ic_(?:fish|launcher)\w*|mipmap-[\w-]+/ic_launcher\w*|values/launcher)\.(?:xml|png|webp)',
                path[len(MAIN + 'res/'):]):
            groups.add('icon')
        else:
            return 'full'
    if not paths:
        return 'full'
    if not groups:
        return 'docs'
    if len(groups) > 1:
        groups.discard('unit')
    return next(iter(groups)) if len(groups) == 1 else 'full'


def plan(event, base):
    if event != 'pull_request' or not re.fullmatch('[0-9a-f]{40}', base):
        return 'full'
    try:
        diff = subprocess.check_output(['git', 'diff', '--no-renames', '--name-status', '-z', base, 'HEAD', '--'])
        fields = diff.decode('utf-8').split('\0')[:-1]
    except (subprocess.CalledProcessError, UnicodeError):
        return 'full'
    if len(fields) % 2 or any(kind not in ('M', 'A') for kind in fields[::2]):
        return 'full'
    return classify(fields[1::2])


def verify():
    file_choice = JAVA + 'pwa/FileChoice.java'
    widget = MAIN + 'res/layout/live_today_row.xml'
    unit = APP + 'test/java/Example.java'
    assert classify(['README.md', 'docs/help.md']) == 'docs'
    assert classify([unit]) == 'unit'
    assert classify([unit, file_choice]) == 'chooser'
    assert classify([widget]) == 'widget'
    assert classify([MAIN + 'res/drawable/ic_fish.xml']) == 'icon'
    assert classify([widget, file_choice]) == 'full'
    assert classify([]) == 'full'
    for critical in ('docs/install-preview.md', 'CHANGELOG.md', MAIN + 'AndroidManifest.xml',
                     'native-app/android/app/build.gradle', JAVA + 'pwa/LectureService.java',
                     JAVA + 'pwa/AppUpdate.java', JAVA + 'live/TodayData.java', JAVA + 'UrlPolicy.java',
                     '.github/workflows/android-ci.yml', '.github/scripts/sign_cloud_preview.sh', 'unknown'):
        assert classify([widget, critical]) == 'full', critical
    assert plan('schedule', '') == plan('pull_request', '') == 'full'


if __name__ == '__main__':
    verify()
    scope = plan(os.environ['GITHUB_EVENT_NAME'], os.environ.get('BASE_SHA', ''))
    print('Android test scope:', scope)
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
        print('scope=' + scope, file=output)
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a') as summary:
        print('Android test scope: **' + scope + '**', file=summary)
