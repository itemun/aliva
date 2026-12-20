from PIL import Image,ImageDraw,ImageFont
from pathlib import Path
import json,textwrap,sys
# Rebuild the 08.12.2026 synthetic fixture outside the repository. Requires macOS Arial and Pillow.
root=Path(sys.argv[1]).resolve()
root.mkdir(parents=True,exist_ok=False)
fontpath='/System/Library/Fonts/Supplemental/Arial.ttf'
font=ImageFont.truetype(fontpath,25); small=ImageFont.truetype(fontpath,22); bold=ImageFont.truetype('/System/Library/Fonts/Supplemental/Arial Bold.ttf',30)
titles=['Лабораторный отчёт','Протокол исследования','Консультационный лист','Выписка из истории','Биохимическая панель','Дневник измерений','Протокол функционального теста','Сводный отчёт обследования','Контрольная таблица показателей','Приложение к заключению']
manifest=[]
for i,title in enumerate(titles,1):
 im=Image.new('RGB',(1654,2339),'white');d=ImageDraw.Draw(im);y=54;expected=[]
 def line(s,f=font,step=34):
  global y
  d.text((70,y),s,font=f,fill='black');expected.append(s);y+=step
 line(f'{title.upper()} — ТЕСТ {i:02d}',bold,43)
 line('СИНТЕТИЧЕСКИЙ ДОКУМЕНТ. НЕ ДАННЫЕ ПАЦИЕНТА.',small,33)
 line(f'Дата документа: {i:02d}.12.2026. Контрольный код: ALIVA-STRESS-{i:02d}.')
 paragraphs=[
 'Цель: проверить полноту извлечения длинного печатного текста, табличных строк, десятичных значений, единиц измерения и примечаний. Все результаты ниже вымышлены и не предназначены для медицинских решений.',
 'Материал представлен в учебных целях. При распознавании следует сохранить последовательность разделов, различать дату документа и дату следующего действия. Пропущенные сведения обозначены словами «не указано».',
 'Условия регистрации: дневное измерение, контрольная серия, электронный бланк. Сравнение проводится только с исходным изображением. Знаки меньше, больше, плюс и минус являются частью записи и должны сохраняться.',
 ]
 for p in paragraphs:
  for s in textwrap.wrap(p,110):line(s)
  y+=7
 line('ТАБЛИЦА РЕЗУЛЬТАТОВ',bold,43)
 cols=[70,145,635,895,1125,1580];rowh=36;rowcount=24+i%4
 headers=['№','Показатель','Результат','Ед. изм.','Примечание']
 for j,h in enumerate(headers):d.text((cols[j]+7,y+4),h,font=small,fill='black')
 for x in cols:d.line((x,y,x,y+rowh*(rowcount+1)),fill='black',width=1)
 d.line((cols[0],y,cols[-1],y),fill='black',width=1);expected.append(' | '.join(headers));y+=rowh
 rows=[]
 for k in range(1,rowcount+1):
  value=f'{i*10+k/10:.2f}'.replace('.',',');unit=['ммоль/л','г/л','мкмоль/л','Ед/л','%'][k%5]
  cells=[str(k),f'Тестовый показатель {i:02d}-{k:02d}',value,unit,['контроль A','контроль B','не указано'][k%3]]
  for j,s in enumerate(cells):d.text((cols[j]+7,y+4),s,font=small,fill='black')
  d.line((cols[0],y,cols[-1],y),fill='black',width=1);y+=rowh;expected.append(' | '.join(cells));rows.append({'marker':cells[1],'value':value})
 d.line((cols[0],y,cols[-1],y),fill='black',width=1);y+=21
 line('ПРИМЕЧАНИЯ И СЛЕДУЮЩИЕ ДЕЙСТВИЯ',bold,42)
 foot=[
 'Эта таблица проверяет перенос всех строк, включая первую и последнюю. Не объединять числовые значения из соседних колонок. Результаты не являются диагнозом, назначением или оценкой состояния здоровья.',
 f'Рекомендация для проверки планировщика: повторная консультация {i+10:02d}.01.2027.',
 'Дополнительные рекомендации отсутствуют. Не добавлять новых обследований. Важные детали: температура +22 °C; интервал 08:15–09:45; диапазон 0,10–0,90; отметки <0,05 и >100.',
 f'Конец документа. Контрольная метка END-ALIVA-{i:02d}. Все персональные сведения вымышлены.'
 ]
 for p in foot:
  for s in textwrap.wrap(p,110):line(s)
  y+=5
 assert y<2300,(i,y)
 im.save(root/f'doc-{i:02d}.jpg',quality=90)
 text='\n'.join(expected);(root/f'doc-{i:02d}.txt').write_text(text)
 manifest.append({'id':f'doc-{i:02d}','title':title,'chars':len(text),'rows':rows,'date':f'2026-12-{i:02d}','task_date':f'2027-01-{i+10:02d}','image':f'doc-{i:02d}.jpg','expected':text,'end_marker':f'END-ALIVA-{i:02d}'})
(root/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
print(json.dumps([{'id':m['id'],'chars':m['chars'],'rows':len(m['rows']),'jpeg_bytes':(root/m['image']).stat().st_size} for m in manifest]))
