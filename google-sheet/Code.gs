/**
 * DJ Prep → Google Sheet sync (optional).
 *
 * Setup:
 *   1. Create a Google Sheet. Extensions → Apps Script. Replace the code with this file. Save.
 *   2. Deploy → New deployment → type "Web app".
 *        Execute as: Me
 *        Who has access: Anyone
 *      (Google requires "Anyone" for a page on another site to post to it. The URL is
 *       long and unguessable; anyone who has it could add rows, so keep it private.)
 *   3. Copy the web-app URL (ends in /exec) into DJ Prep → Settings → Apps Script URL.
 *
 * The app sends {columns, upserts: [row...], deletes: [id...]}. Rows are matched on "id",
 * so sending the same row twice just overwrites it.
 */

const SHEET_NAME = 'ratings';

function doPost(e) {
  const lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    const body = JSON.parse(e.postData.contents);
    const columns = body.columns;
    const sheet = getSheet_(columns);

    const header = sheet.getRange(1, 1, 1, sheet.getLastColumn()).getValues()[0];
    const idCol = header.indexOf('id');
    const lastRow = sheet.getLastRow();
    const ids = lastRow > 1
      ? sheet.getRange(2, idCol + 1, lastRow - 1, 1).getValues().map(function (r) { return String(r[0]); })
      : [];
    const rowOf = {};
    ids.forEach(function (id, i) { rowOf[id] = i + 2; });

    (body.upserts || []).forEach(function (obj) {
      const values = header.map(function (h) { return obj[h] === undefined ? '' : obj[h]; });
      const r = rowOf[obj.id];
      if (r) {
        sheet.getRange(r, 1, 1, header.length).setValues([values]);
      } else {
        sheet.appendRow(values);
        rowOf[obj.id] = sheet.getLastRow();
      }
    });

    // Delete from the bottom up so row numbers stay valid.
    const toDelete = (body.deletes || [])
      .map(function (id) { return rowOf[id]; })
      .filter(Boolean)
      .sort(function (a, b) { return b - a; });
    toDelete.forEach(function (r) { sheet.deleteRow(r); });

    return json_({ ok: true, upserted: (body.upserts || []).length, deleted: toDelete.length });
  } catch (err) {
    return json_({ ok: false, error: String(err) });
  } finally {
    lock.releaseLock();
  }
}

function doGet() {
  return json_({ ok: true, message: 'DJ Prep sync endpoint is running.' });
}

function getSheet_(columns) {
  const ss = SpreadsheetApp.getActiveSpreadsheet();
  let sheet = ss.getSheetByName(SHEET_NAME);
  if (!sheet) sheet = ss.insertSheet(SHEET_NAME);
  if (sheet.getLastRow() === 0) {
    sheet.appendRow(columns);
    sheet.setFrozenRows(1);
  } else {
    // Add any new columns the app has started sending.
    const header = sheet.getRange(1, 1, 1, sheet.getLastColumn()).getValues()[0];
    columns.forEach(function (c) {
      if (header.indexOf(c) === -1) {
        sheet.getRange(1, sheet.getLastColumn() + 1).setValue(c);
      }
    });
  }
  return sheet;
}

function json_(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
