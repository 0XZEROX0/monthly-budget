# Voice entries with Gemini (phone and watch)

Say it to Gemini, and it lands in the budget without opening the app:

> **"Hey Google, add a task: expense 50 food"**
> "Hey Google, add to my tasks: spent 120 on lunch from bank"
> "Hey Google, add a task: income 5000 salary into bank"
> "Hey Google, add a task: مصروف ٥٠ أكل"

Gemini can't call a sideloaded app directly yet (Google's AppFunctions link between Gemini and
other apps is still invite-only), but it can add Google Tasks, on the phone and on the watch.
This small Google Apps Script, running in your own Google account, checks your tasks every
minute. Each budget task becomes an entry in the app, and the task is ticked off with a note
saying what was added, e.g. "Added to Monthly Budget: Expense 50 · Food from Cash". The phone
shows it right away; the watch at its next sync (hourly, or when you open it).

## What counts as a budget task

- A task with a number and a word like **expense, spent, paid, bought, income, received,
  earned** (or مصروف، صرفت، دفعت، دخل، قبضت). "Call mom at 5" is left alone.
- Or anything with a number in a Google Tasks list named **Budget**.

Then:

- **Amount:** the first number. "1,250", "2k", "£50", "75 EGP", "٥٠" all work.
- **Category:** the one you say ("food"), or a close word ("groceries" finds Food, "uber" finds
  Transportation). If none fits, Other.
- **Account:** the one you say ("from bank", "bank car"), otherwise `DEFAULT_ACCOUNT`, otherwise
  your Cash account.
- **Description:** whatever else you said, e.g. "spent 120 on lunch with Sara" → "Lunch with sara".
- If there's no amount, the task stays open with a note saying so.

## Setup (once, about 5 minutes)

1. Sign in to Google with the account that **owns the Firebase project** and that you sign in
   to the app with. Open <https://script.google.com> and press **New project**. Name it
   "Budget voice".
2. Project Settings (gear) › tick **Show "appsscript.json" manifest file in editor**.
3. Editor: replace `Code.gs` with this folder's `Code.gs`. Press **+** › Script, name it
   `Parse`, and paste this folder's `Parse.gs`. Replace `appsscript.json` with this folder's
   `appsscript.json`. Save.
4. Optional: Project Settings › Script properties › add `DEFAULT_ACCOUNT` (e.g. `Bank`) if most
   of what you say comes out of another account than Cash.
5. In the editor pick `setUp` and press **Run**. Allow the permissions (Google warns it's an
   unverified app because it's your own script: Advanced › Go to Budget voice). The log should
   show your user id and "Ready".
6. Gemini app on the phone › your picture › **Apps** (or Extensions) › make sure **Google
   Tasks** is on. On a Galaxy phone Gemini may use Samsung Reminder instead; saying
   "**add to Google Tasks**: expense 50 food" makes it pick Google Tasks.

To test: say "Hey Google, add a task: expense 50 food", then within a minute check the app, or
open Google Tasks › Completed. In the script, **Executions** shows each run and any error.

## Cost

Free. A minute with no budget task reads only your task lists. Firestore is touched only when
there's something to add (one read of settings, one write per entry).
