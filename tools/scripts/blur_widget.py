from PIL import Image, ImageFilter
import os
src=r'<截图路径>'; out=r'<站点目录>/assets/screenshots/widget.jpg'
im=Image.open(src).convert('RGB')
boxes=[(350,445,720,550),(70,180,285,415),(310,180,525,415),(550,180,790,415)]
for (x1,y1,x2,y2) in boxes:
    region=im.crop((x1,y1,x2,y2))
    small=region.resize((max(1,(x2-x1)//14),max(1,(y2-y1)//14)), Image.NEAREST)
    region=small.resize(((x2-x1),(y2-y1)), Image.NEAREST).filter(ImageFilter.GaussianBlur(5))
    im.paste(region,(x1,y1))
im.save(out,'JPEG',quality=85,optimize=True,progressive=True)
print(os.path.getsize(out), im.size)
