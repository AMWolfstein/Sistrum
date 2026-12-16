from PIL import Image, ImageDraw, ImageFont
import numpy as np
from scipy import ndimage as nd
T='/home/amwolfstein/OpenBot/Shared/Transfers/0261e5d2-7fcc-40d1-9ded-c008f3a97629/'
arr=np.array(Image.open('logo-original.png').convert('RGBA'))
arr[arr[...,3]<8]=0
logo=Image.fromarray(arr,'RGBA')
logo.save('foreground.png')
S=1080; dp=S/108
s=70*dp/935; sc=s
L=logo.resize((round(1024*s),)*2,Image.LANCZOS)
F=Image.new('RGBA',(S,S)); F.alpha_composite(L,(round(S/2-512*s),round(S/2-515*s)))
ba=np.array(Image.open('background-original.png').convert('RGBA'))
inside=nd.binary_erosion(ba[...,3]>200,iterations=2)
idx=nd.distance_transform_edt(~inside,return_distances=False,return_indices=True)
rgb=ba[...,:3][idx[0],idx[1]]
B=Image.fromarray(rgb,'RGB').convert('RGBA').crop((17,17,1007,1007)).resize((S,S),Image.LANCZOS)
full=Image.alpha_composite(B,F)
m=Image.new('RGBA',(S,S)); fa=np.asarray(F)
def view(img,shape,size=300):
    v=img.crop((18*dp,18*dp,90*dp,90*dp)).resize((size*3,)*2,Image.LANCZOS)
    k=Image.new('L',v.size); d=ImageDraw.Draw(k); e=size*3-1
    if shape=='c': d.ellipse((0,0,e,e),fill=255)
    else: d.rounded_rectangle((0,0,e,e),radius=size*3*shape,fill=255)
    v.putalpha(k); return v.resize((size,size),Image.LANCZOS)
mono=Image.new('RGBA',(S,S),(214,227,255,255))
s=sc
M=Image.open('monochrome-original.png').convert('RGBA').getchannel('A')
M=M.resize(L.size,Image.LANCZOS)
C=Image.new('L',(S,S)); C.paste(M,(round(S/2-512*sc),round(S/2-515*sc)))
ma=np.asarray(C).astype(float)/255
mono.alpha_composite(Image.fromarray(np.dstack([np.full_like(ma,20),np.full_like(ma,45),np.full_like(ma,95),ma*255]).astype('uint8'),'RGBA'))
W,H=1460,860
P=Image.new('RGB',(W,H),(28,28,32)); d=ImageDraw.Draw(P)
f=ImageFont.load_default(size=28)
items=[(full,'c','Circle'),(full,.38,'Squircle'),(full,.18,'Rounded square'),(mono,'c','Themed (monochrome)')]
for i,(img,sh,t) in enumerate(items):
    x=50+i*355; v=view(img,sh); P.paste(v,(x,90),v)
    d.text((x+150,430),t,fill='white',font=f,anchor='mm')
d.text((W/2,540),'Actual size on a home screen',fill=(160,160,165),font=f,anchor='mm')
for i,(img,sh,t) in enumerate(items):
    v=view(img,sh,144); x=278+i*255; P.paste(v,(x,620),v)
P.save('sistrum-icon-preview.png')
