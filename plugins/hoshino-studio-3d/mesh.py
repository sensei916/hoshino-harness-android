"""Offline mesh construction, topology tests and deterministic, lit four-view plates."""
import json
import math
import os
import struct
import sys
import numpy as np
import trimesh as tm
from PIL import Image, ImageDraw

def matrix(a, axis):
    return tm.transformations.rotation_matrix(a,axis)

def tint(mesh, rgb):
    # Concave vertices have a higher occlusion weight. This is curvature shading, not baked light transport.
    n = mesh.vertex_normals
    i,j = mesh.edges_unique.T
    weight = np.maximum(0,1-(n[i]*n[j]).sum(axis=1))
    occlusion = np.zeros(len(n))
    np.add.at(occlusion, i, weight)
    np.add.at(occlusion, j, weight)
    light = 1 - 0.26*np.clip(occlusion,0,1)
    colors = np.uint8(np.clip(np.array(rgb)*light[:,None],0,255))
    mesh.visual.vertex_colors=np.c_[colors,np.full(len(n),255,dtype=np.uint8)]
    return mesh

def gyroscope():
    # Independent, nested gimbals. The bearings leave clearance for each inner ring.
    items=[]
    jade=(49,228,193)
    ice=(110,156,247)
    steel=(101,123,157)
    gold=(251,170,73)
    for idx,(r,w,tilt,angle,color) in enumerate([
        (1.48,.063,.37,.12,ice),(1.22,.057,1.25,-.62,jade),(.94,.075,.86,1.1,steel)]):
        rot=matrix(angle,[0,0,1])@matrix(tilt,[1,0,0])
        ring=tm.creation.torus(r,w,major_sections=72,minor_sections=12)
        items.append(tint(ring.apply_transform(rot),color))
        for k in range(2):
            h=tm.creation.cylinder(.106,.145,sections=24)
            h.apply_translation((0,0,.17))
            h.apply_translation((r*(-1)**k,0,0))
            items.append(tint(h.apply_transform(rot),gold if idx==0 else ice))
    core=tm.creation.icosphere(subdivisions=1,radius=.68)
    core.apply_transform(matrix(.25,[1,1,0]))
    items.append(tint(core,gold))
    for v in core.vertices:
        node=tm.creation.icosphere(subdivisions=1,radius=.026)
        items.append(tint(node.apply_translation(v*1.085),jade))
    return tm.util.concatenate(items)

def construct(q):
    shape=q.get('shape','gyroscope')
    if shape=='gyroscope': return gyroscope()
    dims=np.array(q.get('dimensions',[2,1.5,1]),dtype=float)
    if dims.shape!=(3,) or not ((dims>0)&(dims<10000)).all(): raise ValueError('dimensions')
    bevel=min(float(q.get('bevel',.08)),float(dims.min()*.4))
    if shape=='box':
        if bevel<=0: obj=tm.creation.box(extents=dims)
        else:
            corners=tm.creation.box(extents=dims-2*bevel).vertices
            pts=tm.creation.icosphere(subdivisions=2,radius=bevel).vertices
            obj=tm.convex.convex_hull(np.vstack([pts+c for c in corners]))
    elif shape=='sphere': obj=tm.creation.icosphere(subdivisions=3,radius=dims[0]*.5)
    elif shape=='cylinder': obj=tm.creation.cylinder(radius=dims[0]*.5,height=dims[2],sections=64)
    else: raise ValueError('shape')
    # Preserve planar normals where adjacent faces meet at an intentional crease.
    return tint(obj,(69,204,197))

def load(path):
    if os.stat(path).st_size>96*1024*1024: raise ValueError('model size')
    with open(path,'rb') as src:
        magic,version,length,n,kind=struct.unpack('<4sIIII',src.read(20))
        if magic!=b'glTF' or version!=2 or kind!=0x4e4f534a or n>8*1024*1024 or length!=os.stat(path).st_size: raise ValueError('GLB header')
        doc=json.loads(src.read(n))
        if any('uri' in x for k in ['images','buffers'] for x in doc.get(k,[])): raise ValueError('external references')
        if sum(a.get('count',0) for a in doc.get('accessors',[]))>10_000_000: raise ValueError('accessor size')
    mesh=tm.load_scene(path,file_type='glb',process=False).to_mesh()
    if len(mesh.faces)==0 or len(mesh.faces)>1500000 or not np.isfinite(mesh.vertices).all(): raise ValueError('empty or invalid faces')
    mesh.merge_vertices(merge_tex=True,merge_norm=True)
    return mesh

def validate(mesh,budget):
    multiplicity=np.bincount(mesh.edges_unique_inverse)
    invalid=int((multiplicity!=2).sum())
    degenerate=int((mesh.area_faces<=1e-14).sum())
    center=mesh.bounds.mean(axis=0)
    scale=float(mesh.extents.max())
    fixed=mesh.copy()
    fixed.fix_normals(multibody=True)
    flipped=int(((mesh.face_normals*fixed.face_normals).sum(axis=1)<0).sum())
    result=dict(faces=len(mesh.faces),vertices=len(mesh.vertices),nonmanifoldEdges=invalid,
                degenerateFaces=degenerate,flippedNormals=flipped,extents=mesh.extents.tolist(),
                center=center.tolist(),budget=budget,watertight=bool(mesh.is_watertight))
    checks=dict(mesh_manifold=invalid==0 and degenerate==0 and bool(mesh.is_watertight),
                normals_valid=flipped==0 and bool(mesh.is_winding_consistent) and mesh.volume>0,
                poly_budget=len(mesh.faces)<=budget,
                origin_scale=0.00001<=scale<=10000 and float(np.linalg.norm(center))<=scale*.1)
    result.update(checks={key:bool(value) for key,value in checks.items()},ok=bool(all(checks.values())))
    return result

def render(mesh,angle,side=520,elevation=.38):
    # Orthographic projection of actual triangles, with per-pixel Z visibility and directional specular light.
    v=mesh.vertices-mesh.bounds.mean(axis=0)
    v=v/(np.max(np.linalg.norm(v,axis=1)) or 1)
    rot=(matrix(elevation-math.pi/2,[1,0,0])@matrix(angle,[0,0,1]))[:3,:3]
    xyz=(v@rot.T)*np.array([.44,-.44,1])
    xyz[:,:2]=(xyz[:,:2]+.5)*side
    normal=mesh.face_normals@rot.T
    light=np.array([-.48,.65,.585])
    halfway=np.array([-.30,.3,.905])
    base=mesh.visual.face_colors[:,:3].astype(float)
    diffuse=np.maximum(normal@light,0)[:,None]
    shine=np.maximum(normal@halfway,0)[:,None]**26
    rim=(1-np.abs(normal[:,2:3]))**2.6
    color=np.uint8(np.clip(base*(.47+.65*diffuse)+158*shine+rim*[23,51,67],0,255))
    y,x=np.mgrid[:side,:side]
    halo=np.exp(-((x-side*.48)**2+(y-side*.48)**2)/(side**2*.12))
    pixels=np.uint8([8,14,25]+halo[:,:,None]*[10,30,37])
    depth=np.full((side,side),-np.inf)
    for i,face in enumerate(mesh.faces):
        if normal[i,2]<-.0001:continue
        tri=xyz[face]
        lo=np.maximum(tri[:,:2].min(axis=0).astype(int),0)
        hi=np.minimum(tri[:,:2].max(axis=0).astype(int)+1,side)
        region=np.s_[lo[1]:hi[1],lo[0]:hi[0]]
        ax,ay,az=tri[0]
        dx,dy,dz=tri[1]-tri[0]
        ex,ey,ez=tri[2]-tri[0]
        det=dx*ey-dy*ex
        if abs(det)<1e-8:continue
        px=x[region]-ax
        py=y[region]-ay
        u=(px*ey-py*ex)/det
        w=(dx*py-dy*px)/det
        z=az+u*dz+w*ez
        visible=(u>=-1e-6)&(w>=-1e-6)&(u+w<=1.000001)&(z>depth[region])
        depth[region][visible]=z[visible]
        pixels[region][visible]=color[i]
    return Image.fromarray(pixels),float(np.isfinite(depth).mean())

def plate(mesh,path):
    if len(mesh.faces)>120000:raise ValueError('use a reduced preview mesh')
    grid=Image.new('RGB',(1080,1080),(10,20,33))
    ratios=[]
    for i,a in enumerate([.28,1.85,3.42,4.99]):
        img,ratio=render(mesh,a)
        ratios.append(ratio)
        grid.paste(img,((i%2)*540+10,(i//2)*540+10))
    grid.save(path,'JPEG',quality=72,optimize=True)
    return dict(views=4,pixels=[1080,1080],coverage=ratios,ok=all(.003<t<.97 for t in ratios))

if __name__=='__main__':
    q=json.load(sys.stdin)
    if q['action']=='build':
        obj=construct(q)
        obj.export(q['path'],file_type='glb',include_normals=True)
    obj=load(q['path'])
    result=validate(obj,int(q.get('budget',120000)))
    if 'plate' in q:
        result['plate']=plate(obj,q['plate'])
        result['checks']['render_4view']=result['plate']['ok']
        result['ok']=result['ok'] and result['plate']['ok']
    print(json.dumps(result,allow_nan=False))
