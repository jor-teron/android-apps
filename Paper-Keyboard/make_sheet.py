import cv2, numpy as np, json
from reportlab.pdfgen import canvas
from reportlab.lib.units import mm
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
pdfmetrics.registerFont(TTFont('DVB','/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf'))
pdfmetrics.registerFont(TTFont('DV','/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf'))
PW,PH=297,210; PITCH=18; UNITS=15; OX=(PW-UNITS*PITCH)/2; OY=52
rows=[[("`",1)]+[(c,1) for c in "1234567890-="]+[("Backspace",2)],
 [("Tab",1.5)]+[(c,1) for c in "QWERTYUIOP[]"]+[("\\",1.5)],
 [("Caps",1.75)]+[(c,1) for c in "ASDFGHJKL;'"]+[("Enter",2.25)],
 [("Shift",2.25)]+[(c,1) for c in "ZXCVBNM,./"]+[("Shift",2.75)],
 [("Esc",1.25),("Ctrl",1.25),("Alt",1.25),("Space",5.25)]+[(c,1) for c in "←↑↓→"]+[("Del",2)]]
for r in rows: assert abs(sum(u for _,u in r)-15)<1e-9
CS,CI=18,10; MS=14; QZ=3  # marker black size, quiet zone (mm)
D=cv2.aruco.getPredefinedDictionary(cv2.aruco.DICT_4X4_50)
boxes=[]  # (name,x0,y0,x1,y1) in mm, top-left origin
c=canvas.Canvas("paper-keyboard-aruco-sample.pdf",pagesize=(PW*mm,PH*mm))
c.setTitle("Paper Keyboard - ArUco sample sheet")
Y=lambda y:(PH-y)*mm  # mm from top -> pt from bottom
# corners
c.setFillColorRGB(0,0,0); c.setStrokeColorRGB(0,0,0)
x0,y0=CI,CI; c.circle((x0+CS/2)*mm,Y(y0+CS/2),CS/2*mm,stroke=0,fill=1); boxes.append(("corner TL circle",x0,y0,x0+CS,y0+CS))
x0=PW-CI-CS; c.rect(x0*mm,Y(CI+CS),CS*mm,CS*mm,stroke=0,fill=1); boxes.append(("corner TR square",x0,CI,x0+CS,CI+CS))
x0,y0=CI,PH-CI-CS; p=c.beginPath(); p.moveTo(x0*mm,Y(y0+CS)); p.lineTo((x0+CS)*mm,Y(y0+CS)); p.lineTo((x0+CS/2)*mm,Y(y0)); p.close(); c.drawPath(p,stroke=0,fill=1); boxes.append(("corner BL triangle",x0,y0,x0+CS,y0+CS))
x0,y0=PW-CI-CS,PH-CI-CS; AW=6; cx,cy=x0+CS/2,y0+CS/2
c.rect(x0*mm,Y(cy+AW/2),CS*mm,AW*mm,stroke=0,fill=1); c.rect((cx-AW/2)*mm,Y(y0+CS),AW*mm,CS*mm,stroke=0,fill=1); boxes.append(("corner BR plus",x0,y0,x0+CS,y0+CS))
# markers
def marker(mid,cx,cy):
    bits=cv2.aruco.generateImageMarker(D,mid,6)  # 6x6 incl. 1-cell black border
    cell=MS/6; x0,y0=cx-MS/2,cy-MS/2
    for j in range(6):
        for i in range(6):
            if bits[j,i]==0: c.rect((x0+i*cell)*mm,Y(y0+(j+1)*cell),cell*mm+0.05,cell*mm+0.05,stroke=0,fill=1)
    boxes.append((f"ArUco id {mid} (+{QZ}mm quiet zone)",x0-QZ,y0-QZ,x0+MS+QZ,y0+MS+QZ))
    c.setFont("DV",6); c.setFillColorRGB(.45,.45,.45); c.drawCentredString(cx*mm,Y(y0+MS+QZ+2.2) if cy<100 else Y(y0-QZ-0.8),f"#{mid}"); c.setFillColorRGB(0,0,0)
    return dict(id=mid,center_mm=[cx,cy],x_mm=[round(x0,2),round(x0+MS,2)],y_mm=[round(y0,2),round(y0+MS,2)])
xs=[PW/2-64.5,PW/2,PW/2+64.5]; info=[]
for k,x in enumerate(xs): info.append(marker(k,x,CI+CS/2))
for k,x in enumerate(xs): info.append(marker(3+k,x,PH-CI-CS/2))
# keys
G=0.8; R=1.6
for ri,row in enumerate(rows):
    x=OX; y=OY+ri*PITCH
    for lab,u in row:
        w=u*PITCH; c.setStrokeColorRGB(.6,.6,.6); c.setLineWidth(0.6)
        c.roundRect((x+G)*mm,Y(y+PITCH-G),(w-2*G)*mm,(PITCH-2*G)*mm,R*mm,stroke=1,fill=0)
        fs=13 if len(lab)==1 else 8.5; c.setFont("DVB",fs); c.setFillColorRGB(0,0,0)
        c.drawCentredString((x+w/2)*mm,Y(y+PITCH/2)-fs*0.35,lab)
        x+=w
    boxes.append((f"key row {ri+1}",OX,y,OX+UNITS*PITCH,y+PITCH))
# text
c.setFont("DVB",11); c.drawCentredString(PW/2*mm,Y(44),"PAPER KEYBOARD  ·  A4 landscape  ·  print at 100%"); boxes.append(("title",80,40,217,45))
c.setFont("DV",7.5); c.setFillColorRGB(.3,.3,.3)
c.drawCentredString(PW/2*mm,Y(152),"Paper Keyboard – sample sheet (shapes + ArUco backup markers) – print at 100%"); boxes.append(("caption",90,149,207,153))
c.drawCentredString(PW/2*mm,Y(157.5),"Corners: circle · square · triangle · plus.  Backup markers: ArUco DICT_4X4_50, IDs 0–5, 14 mm. Keep at least 4 markers/shapes visible."); boxes.append(("hint",50,155,247,159))
c.showPage(); c.save()
# overlap check
bad=[]
for i in range(len(boxes)):
    for j in range(i+1,len(boxes)):
        a,b=boxes[i],boxes[j]
        if a[1]<b[3] and b[1]<a[3] and a[2]<b[4] and b[2]<a[4]: bad.append((a[0],b[0]))
inpage=all(0<=b[1] and b[3]<=PW and 0<=b[2] and b[4]<=PH for b in boxes)
json.dump(dict(markers=info,overlaps=bad,in_page=inpage),open("check.json","w"),indent=1)
print(json.dumps(dict(markers=info,overlaps=bad,in_page=inpage)))
