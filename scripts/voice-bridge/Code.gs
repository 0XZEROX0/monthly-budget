// Voice entries through Gemini / Google Assistant.
//
// Say "Hey Google, add a task: expense 50 food" on the phone or the watch. Gemini puts that in
// Google Tasks; every minute this script (in your own Google account) turns budget tasks into
// real entries in the app's Firestore, marks the task done and says what was added in its notes.
// The phone shows it at once and the watch at its next sync.
// Setup: scripts/voice-bridge/README.md
//
// Optional Script properties (Project Settings › Script properties):
//   DEFAULT_ACCOUNT  account to use when none is said. Default: your Cash account.
//   UID              your Firebase user id, if looking it up by this account's email fails.
//   PROJECT_ID       the Firebase project. Default: monthly-budget-393b6.

var VB_FAILED = 'Monthly Budget could not add this'

function addVoiceEntries() {
  var props = PropertiesService.getScriptProperties()
  var found = []
  vbTaskLists().forEach(function (list) {
    vbTasks(list.id).forEach(function (task) {
      if (task.status !== 'needsAction' || !task.title) return
      // Already tried and refused: leave it for you to fix or delete.
      if (task.notes && task.notes.indexOf(VB_FAILED) === 0) return
      if (vbIsBudgetTask(task.title, list.title)) found.push({ list: list, task: task })
    })
  })
  if (!found.length) return

  var project = props.getProperty('PROJECT_ID') || 'monthly-budget-393b6'
  var uid = vbUid(project, props)
  var base = 'projects/' + project + '/databases/(default)/documents'
  var headers = { Authorization: 'Bearer ' + ScriptApp.getOAuthToken(), 'x-goog-user-project': project }
  var settingsDoc = vbCall('get', 'https://firestore.googleapis.com/v1/' + base + '/users/' + uid + '/settings/main', headers)
  var settings = vbPlain({ mapValue: { fields: settingsDoc.fields } })
  var tz = Session.getScriptTimeZone()

  found.forEach(function (f) {
    var task = f.task
    var p = vbParse(task.title, settings, props.getProperty('DEFAULT_ACCOUNT'))
    if (p.error) {
      task.notes = VB_FAILED + ': no amount found. Change the task to say how much, e.g. "expense 50 food".'
      Tasks.Tasks.patch({ notes: task.notes }, f.list.id, task.id)
      return
    }
    // When it was said: the task's creation time isn't given, its last change is close enough.
    var when = new Date(task.updated || Date.now())
    var date = Utilities.formatDate(when, tz, 'yyyy-MM-dd')
    var fields = {
      kind: { stringValue: p.kind },
      date: { stringValue: date },
      month: { stringValue: date.slice(0, 7) },
      amount: { doubleValue: p.amount },
      description: { stringValue: p.description },
      category: { stringValue: p.category },
      time: { stringValue: Utilities.formatDate(when, tz, 'HH:mm') },
    }
    if (p.account) fields.account = { stringValue: p.account }
    // One entry per task, so a second run after a failure replaces it instead of adding it twice.
    var name = base + '/users/' + uid + '/transactions/voice-' + task.id
    vbCall('post', 'https://firestore.googleapis.com/v1/' + base + ':commit', headers, {
      writes: [{
        update: { name: name, fields: fields },
        // Server time, like the app: other devices fetch entries changed after the newest they've seen.
        updateTransforms: [{ fieldPath: 'updatedAt', setToServerValue: 'REQUEST_TIME' }],
      }],
    })
    var said = (p.kind === 'income' ? 'Income ' : 'Expense ') + p.amount + ' · ' + p.category +
      (p.account ? (p.kind === 'income' ? ' into ' : ' from ') + p.account : '') + (p.description ? ' · ' + p.description : '')
    Tasks.Tasks.patch({ status: 'completed', notes: 'Added to Monthly Budget: ' + said }, f.list.id, task.id)
  })
}

/** Run once by hand: checks your setup and starts the every-minute timer. */
function setUp() {
  var props = PropertiesService.getScriptProperties()
  var project = props.getProperty('PROJECT_ID') || 'monthly-budget-393b6'
  Logger.log('Firebase user: ' + vbUid(project, props))
  ScriptApp.getProjectTriggers().forEach(function (t) { ScriptApp.deleteTrigger(t) })
  ScriptApp.newTrigger('addVoiceEntries').timeBased().everyMinutes(1).create()
  addVoiceEntries()
  Logger.log('Ready. Try: "Hey Google, add a task: expense 50 food".')
}

function vbTaskLists() {
  var out = []
  var token
  do {
    var page = Tasks.Tasklists.list({ maxResults: 100, pageToken: token })
    out = out.concat(page.items || [])
    token = page.nextPageToken
  } while (token)
  return out
}

function vbTasks(listId) {
  var out = []
  var token
  do {
    var page = Tasks.Tasks.list(listId, { showCompleted: false, showHidden: false, maxResults: 100, pageToken: token })
    out = out.concat(page.items || [])
    token = page.nextPageToken
  } while (token)
  return out
}

/** The app's user id for this Google account, looked up once and remembered. */
function vbUid(project, props) {
  var uid = props.getProperty('UID')
  if (uid) return uid
  var email = Session.getEffectiveUser().getEmail()
  var res = vbCall('post', 'https://identitytoolkit.googleapis.com/v1/projects/' + project + '/accounts:lookup',
    { Authorization: 'Bearer ' + ScriptApp.getOAuthToken(), 'x-goog-user-project': project }, { email: [email] })
  var user = res && res.users && res.users[0]
  if (!user) throw new Error('No app user signed in with ' + email + '. Sign in to the app with this Google account, or set the UID script property.')
  props.setProperty('UID', user.localId)
  return user.localId
}

function vbCall(method, url, headers, payload) {
  var opts = { method: method, headers: headers, muteHttpExceptions: true }
  if (payload) {
    opts.contentType = 'application/json'
    opts.payload = JSON.stringify(payload)
  }
  var res = UrlFetchApp.fetch(url, opts)
  if (res.getResponseCode() >= 300) throw new Error(url.split('?')[0] + ' ' + res.getResponseCode() + ': ' + res.getContentText())
  return JSON.parse(res.getContentText() || 'null')
}

/** A Firestore typed value to a plain one (maps and arrays included). */
function vbPlain(v) {
  if (!v) return null
  if ('stringValue' in v) return v.stringValue
  if ('integerValue' in v) return Number(v.integerValue)
  if ('doubleValue' in v) return v.doubleValue
  if ('booleanValue' in v) return v.booleanValue
  if ('timestampValue' in v) return v.timestampValue
  if ('arrayValue' in v) return (v.arrayValue.values || []).map(vbPlain)
  if ('mapValue' in v) {
    var out = {}
    var f = v.mapValue.fields || {}
    Object.keys(f).forEach(function (k) { out[k] = vbPlain(f[k]) })
    return out
  }
  return null
}
