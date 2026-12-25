import os,tempfile,subprocess,time,json,urllib.request
from playwright.sync_api import sync_playwright,expect
with tempfile.TemporaryDirectory() as d:
 p=subprocess.Popen(['python','server/app.py'],env=dict(os.environ,LYD_DB=d+'/notes.db',LYD_PORT='18765'),stdout=subprocess.DEVNULL,stderr=open(d+'/log','w'))
 try:
  time.sleep(.5)
  with sync_playwright() as w:
   browser=w.chromium.launch(headless=True,args=['--no-sandbox','--disable-dev-shm-usage'])
   page=browser.new_page(viewport={'width':1280,'height':900})
   errors=[];page.on('pageerror',lambda e:errors.append(str(e)));page.on('console',lambda m: print('CONSOLE:',m.text) if m.type=='error' else None)
   page.goto('http://127.0.0.1:18765/webui');page.locator('#username').fill('testuser');page.locator('#password').fill('test1234');page.locator('#auth-submit').click()
   expect(page.locator('#workspace')).to_be_visible(timeout=12000)
   def api(path,method='GET',data=None,token=None):
    headers={'Content-Type':'application/json','X-Lyd-Client':'android'}
    if token:headers['Authorization']='Bearer '+token
    r=urllib.request.Request('http://127.0.0.1:18765/api'+path,data=json.dumps(data).encode() if data is not None else None,headers=headers,method=method)
    return json.load(urllib.request.urlopen(r))
   token=api('/auth/login','POST',{'username':'testuser','password':'test1234'})['token']
   note=api('/notes','POST',{'title':'Created from Android','body':'# Hello\n- [ ] First\n\n| Item | Cost |\n| --- | --- |\n| Apple | 2 |\n\n'+chr(96)*3+'\nprint(1)\n'+chr(96)*3},token)
   expect(page.get_by_text('Created from Android',exact=True)).to_be_visible(timeout=9000);print('PASS remote list refresh',flush=True)
   page.get_by_text('Created from Android',exact=True).click()
   expect(page.locator('.rich-line.h1')).to_have_text('Hello')
   expect(page.get_by_role('checkbox',name='Complete task')).to_be_visible()
   page.get_by_role('checkbox',name='Complete task').check();page.get_by_role('button',name='+ Column',exact=True).click()
   expect(page.get_by_role('textbox',name='Row 1, column 3')).to_be_visible()
   page.get_by_role('textbox',name='Row 1, column 3').fill('Notes')
   page.get_by_role('button',name='Resize column 1').focus();page.keyboard.press('ArrowRight')
   page.get_by_role('textbox',name='Code block').fill('print(2)\nprint(3)')
   expect(page.locator('#save-state')).to_have_text('Live · synced',timeout=15000)
   updated=api('/notes/'+note['id'],token=token);assert '- [x] First' in updated['body'],updated;assert 'Notes' in updated['body'],updated;assert 'print(3)' in updated['body'],updated;print('PASS rich task/table/code autosync',flush=True)
   page.locator('#new-note').click();page.locator('#title').fill('Shortcuts')
   line=page.locator('.line-text').first;line.click();page.keyboard.type('# ');expect(page.locator('.rich-line.h1')).to_be_visible();page.keyboard.type('Heading');page.keyboard.press('Enter');page.keyboard.type('- ');page.keyboard.type('Item');page.keyboard.press('Enter');expect(page.locator('.list-marker')).to_have_count(2);page.keyboard.press('Enter');expect(page.locator('.list-marker')).to_have_count(1)
   page.keyboard.type(chr(96)*3+' ');expect(page.get_by_role('textbox',name='Code block')).to_be_focused();page.keyboard.type('server code');page.keyboard.press('Enter');page.keyboard.type('line two');expect(page.locator('#save-state')).to_have_text('Live · synced',timeout=15000);print('PASS heading/list/fence shortcuts',flush=True)
   print('source:',page.locator('#body').input_value(),flush=True)
   page.locator('#note-link').click();page.locator('#link-list').get_by_text('Created from Android',exact=True).click();expect(page.locator('.rich-link')).to_be_visible();page.locator('.rich-link').click();expect(page.locator('#title')).to_have_value('Created from Android',timeout=10000);print('PASS internal link navigation',flush=True)
   page.locator('#new-canvas').click();page.locator('#title').fill('Drawing');page.locator('#canvas-fullscreen').click();expect(page.locator('body')).to_have_class('canvas-focus')
   page.locator('#canvas-collapse').click();expect(page.locator('#canvas-rail')).to_be_hidden();page.locator('#canvas-expand-tools').click();expect(page.locator('#canvas-rail')).to_be_visible()
   page.locator('#canvas-rail summary').click();page.locator('#canvas-pattern').select_option('dots');page.locator('#canvas-tool').select_option('marker');page.locator('#canvas-color').fill('#4776e6')
   box=page.locator('#drawing').bounding_box();page.mouse.move(box['x']+40,box['y']+40);page.mouse.down();page.mouse.move(box['x']+110,box['y']+110,steps=6);page.mouse.up()
   page.locator('#undo-stroke').click();page.locator('#redo-stroke').click();page.locator('#canvas-save').click();expect(page.locator('#canvas-state')).to_have_text('Synced',timeout=15000)
   drawing=next(n for n in api('/notes',token=token)['notes'] if n['title']=='Drawing');doc=json.loads(drawing['body']);assert doc['strokes'] and doc['strokes'][0]['width']==18 and doc['paper']['pattern']=='dots',doc
   page.locator('#canvas-fullscreen').click();expect(page.locator('body')).not_to_have_class('canvas-focus');print('PASS canvas full screen, tools, style, undo/redo and save',flush=True)
   page.locator('#new-note').click();page.locator('#title').fill('Remote updates');page.locator('.line-text').first.click();page.keyboard.type('Original');expect(page.locator('#save-state')).to_have_text('Live · synced',timeout=15000);remote=next(n for n in api('/notes',token=token)['notes'] if n['title']=='Remote updates')
   api('/notes/'+remote['id'],'PUT',{'version':remote['version'],'title':remote['title'],'body':'Updated from Android'},token)
   expect(page.locator('.line-text').first).to_have_text('Updated from Android',timeout=12000);print('PASS open note remote sync',flush=True)
   page.screenshot(path=d+'/lyd-web.png')
   assert not errors,errors
   browser.close()
 finally:
  p.terminate();p.wait()
